package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.servlet.http.HttpSession
import com.anjunar.scalaee.ui.browser.{
  AsyncRenderContext,
  Engine,
  HydrationSession,
  NodeParent,
  PageCookies,
  PageHistory,
  RenderRoot,
  RenderTree,
  UiEvent
}
import com.anjunar.scalaee.ui.component.{AbstractComponent, HostNode, Runtime}
import com.anjunar.scalaee.websocket.{CloseCode, CloseCodes}

import scala.collection.mutable
import scala.concurrent.duration.{DurationInt, DurationLong}
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.control.NonFatal

/** The way to one browser. A page may see several of them, one after the other. */
private[remote] trait RemoteConnection {

  /** Sends `text` after everything sent before; never waits. */
  def send(text: String): Unit

  /** Closes it, for the browser to do what `code` means. */
  def close(reason: String, code: CloseCode = RemoteConnection.Again): Unit
}

private[remote] object RemoteConnection {

  /** The browser comes back. 4000 to 4999 are an application's own, and the client takes any of them for that. */
  val Again: CloseCode = CloseCode(4000)

  /** The page is no longer the browser's: it loads the document again. The container closes with the same what a signed-in user has open
    * when the session ends.
    */
  val ForGood: CloseCode = CloseCodes.ViolatedPolicy

  /** Nobody uses the page. The browser shows it on, and asks for another one when somebody is there. */
  val Parked: CloseCode = CloseCode(4001)

  /** The browser has told more than the page takes, and would again: it stays as it is, for the user to copy what is there. */
  val TooLong: CloseCode = CloseCodes.TooBig

  /** The page has failed again and again, and another one of it would, too: the browser shows it as it is, and asks for none. */
  val Broken: CloseCode = CloseCode(4002)

  /** There is no room now, for a page or for its long texts. The browser tries again later. */
  val Full: CloseCode = CloseCodes.TryAgainLater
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
    visit: RemoteVisit,
    scope: RemoteScope,
    cookies: String,
    state: String,
    isKnown: Boolean,
    /** For whom it counts (`RemoteSettings.withMaxPagesEach`). */
    val countedFor: Option[Any],
    make: RemoteVisit => AbstractComponent
) {
  import RemotePage.*

  def caller: Any = visit.caller

  private val environment = visit.environment
  private val dispatcher  = environment.dispatcher
  private val tree        = new RemoteTree(() => wake(), task => dispatcher.execute { () => if (!isEnded) environment.run("frame")(task()) })
  private val root        = new RemoteRoot(tree, visit.url, cookies, this)

  private val texts       = new ui.TextRoom
  private val states      = ui.settings.states.map(new PageStates(_, userOf(caller), state, isKnown, () => root.browserUrl.get))

  private var component: AbstractComponent | Null  = null
  private var connection: RemoteConnection | Null = null
  private var isShown                             = false
  private var isEnded                             = false
  private var isWoken                             = false
  private var isInEvent                           = false
  private var isLooking                           = false
  private var keptOpen                            = 0
  // How often in a row it has failed to say what it remembers, while its user did nothing.
  private var failures                            = 0
  private val parking                             = ui.settings.parking(caller)

  // Messages to the browser, `sent` the number of the last; those it has not confirmed, in order.
  private var sent   = 0
  private val unseen = mutable.ArrayDeque.empty[String]

  // Events of the browser: the last one that is done, and the last that the browser knows to be done.
  private var done = 0
  private var told = 0

  // How many events more it takes now, and when that was reckoned.
  private var patience = MostAtOnce * ui.settings.mostEvents.toDouble
  private var reckoned = System.nanoTime()

  @volatile private var heard = System.nanoTime()

  /** Whether a request of this session may ask for something of the page's: a page without a session has nothing but the secrecy of
    * its addresses.
    */
  def isFor(session: Option[HttpSession]): Boolean = !isGone(caller) && (caller match {
    case RemoteCaller(Some(own), _) => session.contains(own)
    case _                          => true
  })

  def share(what: Any): (String, Subscription) = ui.share(this, what)

  /** The browser loads what is at `address`, and saves it. */
  def load(address: String): Unit = tree.load(address)

  def failed(error: Throwable, where: String): Unit = environment.errors.handle(error, where)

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
      try {
        val made = make(visit)
        scope.provide(made)
        states.foreach(_.provide(made))
        component = Runtime.mountRoot(made, root, environment)
      } catch {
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
      caller match {
        case known: RemoteCaller if known.renewEvery > 0 => out.raw(",\"renew\":").number(known.renewEvery)
        case _                                           => ()
      }
      out.raw(",\"do\":[")
      tree.writeCommands(out, more = false)
      out.raw("]}")
      send(out)
    }

  private def fail(): Unit = {
    if (connection != null) connection.nn.send("""{"failed":true}""")
    end()
  }

  /** The connection is gone. The page waits for its browser. One that leaves has said so, and ended it. */
  def lost(which: RemoteConnection): Unit =
    dispatcher.turn {
      if (connection eq which) {
        connection = null
        heard = System.nanoTime()
        // A page that is not shown yet has nothing that would be worth to come back to.
        if (!isShown || ui.settings.keepFor <= 0.seconds) end()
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
        states.foreach(_.lost())
        told = done
        while (unseen.length > sent - seen) unseen.removeHead()
        unseen.foreach(next.send)
        flush()
      }
      possible
    }

  /** Ends the page: its components are disposed, its browser is told by the end of the connection. */
  def end(code: CloseCode = RemoteConnection.Again): Unit = {
    val isMine = dispatcher.turn {
      val isFirst = !isEnded
      if (isFirst) {
        if (isShown && connection != null && code != RemoteConnection.Broken) states.foreach(keep)
        isEnded = true
        ui.ended(this)
        val _ = texts.holds(0)
        val mounted = component
        component = null
        if (mounted != null) environment.run("end of a page")(mounted.nn.dispose())
        val open = connection
        connection = null
        if (open != null) open.nn.close("the page has ended", code)
        unseen.clear()
      }
      isFirst
    }
    // A handler that signs its user out has its scope until it is done.
    if (isMine) if (dispatcher.isUiThread) dispatcher.execute(() => scope.close()) else scope.close()
  }

  /** Ends the page for good once it is done with what it does. Whoever calls this waits for nothing. */
  def endSoon(): Unit = dispatcher.execute(() => end(RemoteConnection.ForGood))

  /** The browser says for how many seconds its user has done nothing, and seen nothing of the page. */
  def unused(idle: Int, hidden: Int): Unit =
    if (parking.isDue(idle, hidden)) dispatcher.turn { if (keptOpen == 0 && isShown) end(RemoteConnection.Parked) }

  /** The page is not parked until this is closed. */
  def keepOpen(): Subscription = {
    keptOpen += 1
    var isOpen = true
    Subscription.onClose { if (isOpen) { isOpen = false; keptOpen -= 1 } }
  }

  /** Called every two seconds: ends a page that nobody came back to or that is nobody's any more, and lets go of a browser
    * that says nothing.
    */
  def sweep(): Unit = {
    val silence = System.nanoTime() - heard
    if (isGone(caller)) endSoon()
    if (silence > ui.settings.keepFor.toNanos.min(MostSilence.toNanos)) dispatcher.execute { () =>
      if (connection == null) { if (isShown && silence > ui.settings.keepFor.toNanos) end() }
      else if (silence > MostSilence.toNanos) {
        val open = connection.nn
        lost(open)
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
    if (isGone(caller)) end(RemoteConnection.ForGood)
    else if (isShown && !isEnded && connection != null && unseen.length < MostUnseen) {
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
      states.foreach(keepSoon)
    }

  /** Anything may have changed in a turn. The browser gets what the next page needs at once, but not more than twice a second. */
  private def keepSoon(states: PageStates): Unit = if (!isLooking) {
    val wait = states.due - System.nanoTime()
    if (wait <= 0) keepOrEnd(states)
    else {
      isLooking = true
      val _ = dispatcher.schedule(wait.nanos) {
        isLooking = false
        if (!isEnded && connection != null) keepOrEnd(states)
      }
    }
  }

  private def keep(states: PageStates): Unit = {
    failures += 1
    environment.run("state of a page") {
      states.next().foreach(state => connection.nn.send(new JsonText().raw("{\"keep\":").string(state).raw('}').toString))
      failures = 0
    }
  }

  /** An application that shows its user a failure changes the page by that, which is then to be kept again. What fails each time would go
    * round for good, with nobody there: such a page ends.
    */
  private def keepOrEnd(states: PageStates): Unit = {
    keep(states)
    if (failures >= MostFailures) end(RemoteConnection.Broken)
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
        lost(open)
        open.close("an event is missing")
      }
      // What was done before the connection broke is told again, as the browser cannot know.
      val isNext = isShown && !isEnded && message.number == done + 1
      if (isNext && !(message.values.forall(tree.typed(_, _)) && tree.toldAtLength <= ui.settings.longestText)) end(RemoteConnection.TooLong)
      else if (isNext && (!texts.holds(tree.toldAtLength) || isTooFast)) end(RemoteConnection.Full)
      else if (isNext) {
        isInEvent = true
        // One batch for all that the browser has looked at.
        if (message.news.nonEmpty) environment.run("watch") {
          message.news.foreach((number, told) => environment.run("watch")(tree.report(number, told)))
        }
        message.url match {
          case Some(url) => environment.run("popstate")(root.moveTo(url))
          case None      => fire(message)
        }
        isInEvent = false
        done = message.number
        if (!Echoes(message.kind)) failures = 0
        flush()
      }
    }

  /** Counts one more event. */
  private def isTooFast: Boolean = {
    val now  = System.nanoTime()
    val most = ui.settings.mostEvents.toDouble
    patience = math.min(MostAtOnce * most, patience + (now - reckoned) * most / 1e9) - 1
    reckoned = now
    patience < 0
  }

  /** The listeners of the element and of those around it, from the inside out, and then those at the window, as in the
    * browser's document.
    */
  private def fire(message: BrowserEvent): Unit = {
    val target                             = tree.element(message.target)
    val event                              = new RemoteUiEvent(message, target.orNull)
    var current: Option[RemoteElement]     = target
    while (current.nonEmpty && !event.isStopped) {
      val element = current.get
      current = if (message.bubbles) element.parentElement.collect { case above: RemoteElement => above } else None
      if (!element.isDisabled) environment.run(message.kind)(element.fire(event, isAtWindow = false))
    }
    if (!event.isStopped && (message.bubbles || message.target == 0))
      tree.atWindow.toVector.foreach(element => environment.run(message.kind)(element.fire(event, isAtWindow = true)))
  }
}

private[remote] object RemotePage {

  /** The page that `component` is on, if a browser shows it from this server: not in a first answer. */
  def of(component: AbstractComponent): Option[RemotePage] = RenderTree.root(component) match {
    case root: RemoteRoot => Option(root.page).map(_.nn)
    case _                => None
  }

  private def userOf(caller: Any): Option[String] = caller match {
    case known: RemoteCaller => known.user
    case _                   => None
  }

  /** Whether the session has ended that a page belongs to. */
  def isGone(caller: Any): Boolean = caller match {
    case known: RemoteCaller => known.isGone
    case _                   => false
  }

  /** How many messages may be on their way to a browser. */
  private val MostUnseen = 8

  /** For how many seconds of [[RemoteSettings.mostEvents]] a page takes events at once. */
  private val MostAtOnce = 10

  /** After how many failures in a row a page ends: some five seconds, or more where it takes long to fail. */
  private val MostFailures = 10

  /** What a browser tells also of what the page has done itself, and not its user. */
  private val Echoes = Set("#", "scroll", "focus", "blur", "focusin", "focusout")

  /** A browser says something every 20 seconds, and one whose page is in the background every minute at least. */
  private val MostSilence = 150.seconds
}

/** What a browser tells: an event at an element or, where `target` is 0, at the window, or the address that Back or
  * Forward led to; before it the values that its user changed since the last event, and what it has looked at.
  */
private[remote] final class BrowserEvent(
    val target: Int,
    val kind: String,
    val number: Int = 0,
    val values: Vector[(Int, Any)] = Vector.empty,
    val news: Vector[(Int, Vector[Double])] = Vector.empty,
    val url: Option[String] = None,
    val bubbles: Boolean = true,
    val key: String = "",
    val button: Int = -1,
    val x: Double = 0,
    val y: Double = 0,
    val alt: Boolean = false,
    val ctrl: Boolean = false,
    val meta: Boolean = false,
    val shift: Boolean = false,
    val isRepeated: Boolean = false,
    val isComposing: Boolean = false,
    val detail: String = "",
    val scrollTop: Double = 0,
    val scrollLeft: Double = 0,
    /** Where it is not for a listener for a reason that the browser alone knows: the number of the listening element, minus
      * it for a listener at the window, with the selector that the event is inside of, or with none if the page has not
      * answered the one before.
      */
    val refused: Vector[(Int, String)] = Vector.empty,
    /** Whether it happened to something in the element that the page knows nothing of: in an island. */
    val isInner: Boolean = false
)

/** An event on its way through the listeners, `reach` saying where it is. */
private[remote] final class RemoteUiEvent(told: BrowserEvent, target: RemoteElement | Null) extends UiEvent {
  private var listener: RemoteElement | Null = null
  private var isAtWindow                     = false
  private var prevented                      = false
  private var stopped                        = false

  def name: String = told.kind

  def reach(element: RemoteElement, isAtWindow: Boolean): Unit = {
    listener = element
    this.isAtWindow = isAtWindow
  }

  /** There is none of the browser's here. */
  def raw: Any = null

  /** The browser acted long ago, and only the handlers after this one see it. A default that is to be prevented is declared
    * by the listener's rule.
    */
  def preventDefault(): Unit  = prevented = true
  def stopPropagation(): Unit = stopped = true
  def isStopped: Boolean      = stopped

  override def isPrevented: Boolean = prevented
  override def key: String          = told.key
  override def shift: Boolean       = told.shift
  override def ctrl: Boolean        = told.ctrl
  override def alt: Boolean         = told.alt
  override def meta: Boolean        = told.meta
  override def button: Int          = told.button
  override def x: Double            = told.x
  override def y: Double            = told.y
  override def detail: String       = told.detail
  override def scrollTop: Double    = told.scrollTop
  override def scrollLeft: Double   = told.scrollLeft
  override def value: String        = if (listener == null) "" else listener.nn.fieldValue
  override def checked: Boolean     = listener != null && listener.nn.property[Any]("checked").contains(true)

  override private[ui] def isComposing: Boolean                = told.isComposing
  override private[ui] def isRepeated: Boolean                 = told.isRepeated
  override private[ui] def isOnListener: Boolean               = if (isAtWindow) told.target == 0 else !told.isInner && (target eq listener)
  override private[ui] def isInside(selector: String): Boolean = isRefused(selector)

  /** Whether the page had not answered the one before when this one happened. */
  def isBusy: Boolean = isRefused("")

  private def isRefused(why: String): Boolean =
    told.refused.nonEmpty && told.refused.contains((if (isAtWindow) -listener.nn.number else listener.nn.number) -> why)
}

/** The place of a living page's root (16.2), and what the router and the lists ask of its browser (16.5). */
private[remote] final class RemoteRoot(tree: RemoteTree, initialUrl: String, initialCookies: String, val page: RemotePage | Null = null) extends AbstractComponent with RenderRoot {
  var asyncContext: Option[AsyncRenderContext] = None

  private var url       = initialUrl
  private val listeners = mutable.ArrayBuffer.empty[() => Unit]

  private[ui] def nodeParent: NodeParent                     = tree.root
  def isBrowser: Boolean                                     = false
  override def isLive: Boolean                               = true
  private[ui] def hydrationSession: HydrationSession | Null  = null
  override private[ui] def createHostNode(): HostNode | Null = tree.root

  override def browserUrl: Option[String] = Some(url)

  override private[ui] val history: PageHistory = new PageHistory {
    def pushState(next: String): Unit    = { url = next; tree.pushUrl(next) }
    def replaceState(next: String): Unit = { url = next; tree.replaceUrl(next) }
    def back(next: String): Unit         = tree.leaveFor(next)
    def onPopState(listener: () => Unit): Subscription = {
      listeners += listener
      Subscription.onClose { listeners -= listener }
    }
    def afterPaint(body: () => Unit): Unit = tree.afterTurn(body)

    /** While the page is made its browser shows the server's first answer, and has gone to its place in that. */
    def scrollTo(fragment: Option[String]): Boolean = {
      val isThere = fragment.forall(tree.hasId)
      if (isThere && asyncContext.isEmpty) tree.scrollTo(fragment)
      isThere
    }
  }

  override private[ui] val cookies: PageCookies = new PageCookies {
    def all: String             = initialCookies
    def set(text: String): Unit = tree.setCookie(text)
  }

  /** Back or Forward in the browser, which is there already. */
  def moveTo(next: String): Unit = {
    url = next
    listeners.toArray.foreach(_())
  }
}
