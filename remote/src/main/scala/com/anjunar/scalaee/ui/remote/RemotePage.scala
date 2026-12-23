package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.ui.browser.{
  AsyncRenderContext,
  Engine,
  EventDetails,
  HostElement,
  HydrationSession,
  NodeParent,
  RemoteWindow,
  RenderRoot,
  UiEvent
}
import com.anjunar.scalaee.ui.component.{AbstractComponent, HostNode, Runtime}

import scala.collection.mutable
import scala.concurrent.duration.DurationInt
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.control.NonFatal

/** The way to one browser. A page may see several of them, one after the other. */
private[remote] trait RemoteConnection {

  /** Sends `text` after everything sent before; never waits. */
  def send(text: String): Unit
  def close(reason: String): Unit
}

/** A page that lives here for one browser (16.2 to 16.6): its tree, the messages that the browser has not confirmed, and
  * the connection there is at the time. All of its state belongs to the tree's turns.
  *
  * Both directions are numbered queues. The page keeps each message until the browser has seen it, the browser keeps each
  * event until the page is done with it, and after a loss each side sends again what the other does not have. So nothing
  * is lost or done twice, however often the connection breaks.
  */
private[remote] final class RemotePage(
    ui: RemoteUi,
    val token: String,
    val caller: Any,
    visit: RemoteVisit,
    cookies: String,
    make: RemoteVisit => AbstractComponent
) {
  import RemotePage.*

  private val environment = visit.environment
  private val dispatcher  = environment.dispatcher
  private val tree        = new RemoteTree(() => wake(), task => dispatcher.execute { () => if (!isEnded) environment.run("frame")(task()) })
  private val root        = new RemoteRoot(tree, visit.url, cookies)

  private var component: AbstractComponent | Null  = null
  private var connection: RemoteConnection | Null = null
  private var isShown                             = false
  private var isEnded                             = false
  private var isWoken                             = false
  private var isInEvent                           = false

  // Messages to the browser, `sent` the number of the last; those it has not confirmed, in order.
  private var sent   = 0
  private val unseen = mutable.ArrayDeque.empty[String]

  // Events of the browser: the last one that is done, and the last that the browser knows to be done.
  private var done = 0
  private var told = 0

  @volatile private var heard = System.nanoTime()

  /** How many of the browser's nodes the page knows, for the tests. */
  private[remote] def shownNodes: Int = dispatcher.turn(tree.size)

  // ------------------------------------------------------------------------------------------------------- lifetime

  /** Makes the page and shows it once its futures are there, or `loadFor` is over. */
  def begin(first: RemoteConnection): Unit = {
    given ExecutionContext = environment.executionContext
    dispatcher.turn {
      connection = first
      val loading = new AsyncRenderContext()
      root.asyncContext = Some(loading)
      try component = Runtime.mountRoot(make(visit), root, environment)
      catch {
        case NonFatal(error) =>
          environment.errors.handle(error, s"page ${visit.url}")
          fail()
      }
      if (!isEnded) {
        val late  = Promise[Unit]()
        val timer = Engine.after(ui.settings.loadFor) { val _ = late.trySuccess(()) }
        Future.firstCompletedOf(Seq(loading.drain(), late.future)).onComplete { result =>
          timer.close()
          // The browser has a page to show already, the server's first answer: a page whose load failed shows its own way
          // to say so, or it would not have mounted.
          result.failed.foreach(error => environment.errors.handle(error, s"page ${visit.url}"))
          root.asyncContext = None
          show()
        }
      }
    }
  }

  private def show(): Unit =
    if (!isEnded) {
      isShown = true
      val out = new JsonText
      out.raw("{\"n\":").number(sent + 1).raw(",\"token\":").string(token).raw(",\"tree\":")
      tree.writeAll(out)
      out.raw(",\"do\":[")
      tree.writeCommands(out, more = false)
      out.raw("]}")
      send(out)
    }

  private def fail(): Unit = {
    if (connection != null) connection.nn.send("""{"failed":true}""")
    end()
  }

  /** The connection is gone. The page waits for its browser, unless that has said that it leaves. */
  def lost(which: RemoteConnection, leaves: Boolean): Unit =
    dispatcher.turn {
      if (connection eq which) {
        connection = null
        heard = System.nanoTime()
        // A page that is not shown yet has nothing that would be worth to come back to.
        if (leaves || !isShown || ui.settings.keepFor <= 0.seconds) end()
      }
    }

  def resume(seen: Int, next: RemoteConnection): Boolean =
    dispatcher.turn {
      val possible = isShown && !isEnded && seen <= sent && seen >= sent - unseen.length
      if (possible) {
        // The browser knows that the old connection is dead before we do.
        val before = connection
        connection = next
        if (before != null) before.nn.close("another connection took over")
        heard = System.nanoTime()
        next.send(s"""{"resumed":true,"done":$done}""")
        told = done
        while (unseen.length > sent - seen) unseen.removeHead()
        unseen.foreach(next.send)
        flush()
      }
      possible
    }

  /** Ends the page: its components are disposed, its browser is told by the end of the connection. */
  def end(): Unit =
    dispatcher.turn {
      if (!isEnded) {
        isEnded = true
        ui.ended(this)
        val mounted = component
        component = null
        if (mounted != null) environment.run("end of a page")(mounted.nn.dispose())
        val open = connection
        connection = null
        if (open != null) open.nn.close("the page has ended")
        unseen.clear()
      }
    }

  /** Called every two seconds: ends a page that nobody came back to, and lets go of a browser that says nothing. */
  def sweep(): Unit = {
    val silence = System.nanoTime() - heard
    if (silence > ui.settings.keepFor.toNanos.min(MostSilence.toNanos)) dispatcher.execute { () =>
      if (connection == null) { if (isShown && silence > ui.settings.keepFor.toNanos) end() }
      else if (silence > MostSilence.toNanos) {
        val open = connection.nn
        lost(open, leaves = false)
        open.close("nothing heard")
      }
    }
  }

  // ------------------------------------------------------------------------------------------------- to the browser

  /** Something changed: the difference goes out after the current turn, with everything that changes until then. An event
    * sends it itself, at its end.
    */
  private def wake(): Unit =
    if (!isWoken && !isInEvent) {
      isWoken = true
      dispatcher.execute { () =>
        isWoken = false
        flush()
      }
    }

  /** Sends what the browser does not have yet, unless it is behind: then the changes wait and become fewer, since only the
    * last state of each counts.
    */
  private def flush(): Unit =
    if (isShown && !isEnded && connection != null && unseen.length < MostUnseen) {
      val changes = new JsonText
      tree.writeChanges(changes)
      if (!changes.isEmpty || told != done) {
        val out = new JsonText
        out.raw("{\"n\":").number(sent + 1)
        if (told != done) {
          out.raw(",\"done\":").number(done)
          told = done
        }
        if (!changes.isEmpty) out.raw(",\"do\":[").raw(changes.toString).raw(']')
        out.raw('}')
        send(out)
      }
    }

  private def send(message: JsonText): Unit = {
    val text = message.toString
    sent += 1
    unseen += text
    if (connection != null) connection.nn.send(text)
  }

  // ----------------------------------------------------------------------------------------------- from the browser

  def heardFrom(): Unit = heard = System.nanoTime()

  /** The browser has every message up to `number`. */
  def seen(number: Int): Unit =
    dispatcher.turn {
      if (number <= sent) {
        while (unseen.length > sent - number) unseen.removeHead()
        flush()
      }
    }

  /** An event of the browser's user. Its handlers run before this returns, so that a browser gets no further than its page
    * comes along. Where one before it is missing, the connection ends: the browser comes back and tells all of them.
    */
  def event(message: BrowserEvent): Unit =
    dispatcher.turn {
      if (isShown && message.number > done + 1 && connection != null) {
        val open = connection.nn
        lost(open, leaves = false)
        open.close("an event is missing")
      }
      // What was done before the connection broke is told again, as the browser cannot know.
      if (isShown && !isEnded && message.number == done + 1) {
        isInEvent = true
        message.values.foreach { (number, value) => tree.element(number).foreach(_.typed(value)) }
        measure(message.sizes)
        message.url match {
          case Some(url) => environment.run("popstate")(root.moveTo(url))
          case None      =>
            tree.element(message.target).foreach { target =>
              if (message.kind == "scroll") target.scrolled(message.details)
              fire(message, target)
            }
        }
        isInEvent = false
        done = message.number
        flush()
      }
    }

  /** What the elements measure by now: all of them know it before anybody hears of it, and what comes of it is one batch. */
  private def measure(sizes: Vector[(Int, BrowserSize)]): Unit = {
    val changed = sizes.flatMap((number, size) => tree.element(number).filter(_.resized(size)))
    if (changed.nonEmpty) environment.run("size") {
      changed.foreach(element => environment.run("size")(element.fire(RemoteElement.Size, new RemoteUiEvent(EventDetails.empty, element))))
    }
  }

  /** The handlers of the element and of those around it, from the inside out, as in the browser's document. */
  private def fire(message: BrowserEvent, target: RemoteElement): Unit = {
    val event = new RemoteUiEvent(message.details, target)
    var current: Option[RemoteElement] = Some(target)
    while (current.nonEmpty && !event.isStopped) {
      val element = current.get
      current = if (message.bubbles) element.parentElement.collect { case above: RemoteElement => above } else None
      if (element.listensTo(message.kind) && !element.isDisabled)
        environment.run(message.kind)(element.fire(message.kind, event))
    }
  }
}

private object RemotePage {

  /** How many messages may be on their way to a browser. */
  private val MostUnseen = 8

  /** A browser says something every 20 seconds, and one whose page is in the background every minute at least. */
  private val MostSilence = 150.seconds
}

/** What a browser tells: an event at an element, or the address that Back or Forward led to; before it the values that its
  * user changed since the last event, and the sizes that elements have by now.
  */
private[remote] final class BrowserEvent(
    val number: Int,
    val values: Vector[(Int, Any)],
    val sizes: Vector[(Int, BrowserSize)],
    val url: Option[String],
    val target: Int,
    val kind: String,
    val bubbles: Boolean,
    val details: EventDetails
)

private[remote] final class RemoteUiEvent(told: EventDetails, target: RemoteElement) extends UiEvent {
  private var current = told
  private var stopped = false

  def raw: Any                       = current
  override def details: EventDetails = current

  /** The browser acted long ago, and only the handlers after this one see it. A default that is to be prevented is
    * declared (`EventDsl.on`).
    */
  def preventDefault(): Unit  = current = current.asHandled
  def stopPropagation(): Unit = stopped = true
  def isStopped: Boolean      = stopped

  override private[ui] def pathTo(element: HostElement): Option[Vector[HostElement]] = {
    def up(current: HostElement, passed: Vector[HostElement]): Option[Vector[HostElement]] =
      if (current eq element) Some(passed)
      else
        current match {
          case inner: RemoteElement if inner.parentElement.nonEmpty => up(inner.parentElement.get, passed :+ inner)
          case _                                                     => None
        }
    up(target, Vector.empty)
  }
}

/** The place of a living page's root (16.2), and what the router asks of its browser (16.5). */
private[remote] final class RemoteRoot(tree: RemoteTree, initialUrl: String, initialCookies: String) extends AbstractComponent with RenderRoot {
  var asyncContext: Option[AsyncRenderContext] = None

  private var url       = initialUrl
  private val listeners = mutable.ArrayBuffer.empty[() => Unit]

  private[ui] def nodeParent: NodeParent                     = tree.root
  def isBrowser: Boolean                                     = false
  private[ui] def hydrationSession: HydrationSession | Null  = null
  override private[ui] def createHostNode(): HostNode | Null = tree.root

  override def browserUrl: Option[String] = Some(url)

  override private[ui] val remoteWindow: RemoteWindow = new RemoteWindow {
    def push(next: String): Unit                     = { url = next; tree.pushUrl(next) }
    def replace(next: String): Unit                  = { url = next; tree.replaceUrl(next) }
    def scrollTo(fragment: Option[String]): Unit     = tree.scrollTo(fragment)
    def onPopState(listener: () => Unit): Subscription = {
      listeners += listener
      Subscription.onClose { listeners -= listener }
    }
    def cookies: String               = initialCookies
    def setCookie(text: String): Unit = tree.setCookie(text)
  }

  /** Back or Forward in the browser, which is there already. */
  def moveTo(next: String): Unit = {
    url = next
    listeners.toArray.foreach(_())
  }
}
