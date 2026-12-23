package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.remote.{IslandCode, PageRequest, Remote, RemoteFiles, RemotePages, RemoteScope}
import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiErrorHandler}
import com.anjunar.scalaee.ui.document.DocumentRender
import com.anjunar.scalaee.ui.forms.FormMemory
import com.anjunar.scalaee.ui.memory.PageMemory
import com.anjunar.scalaee.ui.remote.{LivePage, RemoteProtocolException}
import com.anjunar.scalaee.ui.router.Router

import java.util.concurrent.{CountDownLatch, Semaphore, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.concurrent.duration.*

/** One page that is open in one browser window (docs/ARCHITECTURE.md 5.3). It lives on for a while without a connection,
  * and belongs to its owner alone.
  *
  * Whatever happens to the page is a task of its UI thread, which is a virtual thread and a turn at a time: a connection's
  * thread only hands over what it has read, so that it hears the rest while a handler takes long. What waits is limited,
  * and beyond that the connection is not read.
  */
private[remote] final class RemotePage(
    val name: String,
    val owner: Owner,
    request: PageRequest,
    scope: RemoteScope,
    pages: RemotePages,
    before: RemotePage.Before
) extends PageHost {
  import RemotePage.*

  private val settings                        = pages.settings
  private val room                            = new Semaphore(MaxWaiting)
  private val isEnded                         = new AtomicBoolean
  private var connection: Subscription | Null = null // in the page's turn
  @volatile private var line: RemoteLine | Null = null
  @volatile private var awaySince             = 0L
  private var isReported                      = false // the watcher's
  private var toldFailure                     = 0L
  private val hiddenFor                       = if (owner.user.isEmpty) settings.hiddenFor.min(settings.hiddenForAnonymous) else settings.hiddenFor
  private val idleFor                         = if (owner.user.isEmpty) settings.idleFor.min(settings.idleForAnonymous) else settings.idleFor
  @volatile private var hiddenSince           = if (before.isHidden) System.nanoTime() else 0L
  @volatile private var usedAt                = System.nanoTime()
  private val keptOpen                        = new AtomicInteger
  private val isParking                       = new AtomicBoolean

  private val errors: UiErrorHandler = (error, where) => {
    if (settings.errors.isEmpty) RemoteLog.error(s"$this: $where failed.", error) else settings.errors.get.handle(error, where)
    tellFailure()
  }

  private val files = new PageFiles(
    new PageFiles.Page {
      def name: String                                  = RemotePage.this.name
      def run(task: => Unit): Unit                      = RemotePage.this.run(task)
      def load(address: String): Unit                   = live.download(address)
      def failed(error: Throwable, where: String): Unit = RemotePage.this.run(errors.handle(error, where))
    },
    pages,
    s"${request.http.contextPath}${RemoteFilter.Prefix}/${settings.name}"
  )

  private val live: LivePage =
    new LivePage(settings.i18n(request), errors, request.address, scope.environment, () => { keeper.settled(); look() }, settings.maxMessageSize)

  private val memory = new PageMemory(before.entries, before.isTold)
  private val keeper =
    new PageKeeper(this, settings, pages.states.sealer(owner.user), memory, before.isKept, () => live.currentAddress, live.environment.dispatcher)

  def isConnected: Boolean = line != null

  /** Whether the session that opened the page is still there, if it was one. It says when it ends, but it may have done so
    * just before the page was one of its pages.
    */
  def isSignedIn: Boolean = request.session.forall(RemoteFilter.isAlive)

  override def toString: String = s"The page ${PageRequest.path(request.address)} of the application '${settings.name}'"

  /** Builds the page for this connection. A browser that shows its document gets the page when it is there as well: what it
    * shows would be replaced by a page that loads otherwise.
    */
  def open(line: RemoteLine): Unit = {
    if (before.served.nonEmpty) awaited = line
    run {
      if (before.served.isEmpty) attach(line, 0)
      build()
      if (before.served.nonEmpty) {
        begun = System.nanoTime()
        Seq(ShowsWithin, LoadsWithin).foreach { within => val _ = live.environment.dispatcher.schedule(within)(()) }
      }
      if (memory.unclaimed.nonEmpty) { val _ = live.environment.dispatcher.schedule(AskedWithin)(guarded(tellUnclaimed())) }
    }
  }

  private def build(): Unit =
    live.open {
      val content = pages.content(request)
      component = content
      scope.provide(content)
      RemoteFiles.FilesContext.provide(files)(using content)
      Remote.PageContext.provide(this)(using content)
      IslandCode.Served.provide(IslandCode.around(request.http.contextPath, settings.islands))(using content)
      PageMemory.context.provide(memory)(using content)
      FormMemory.context.provide(pages.forms)(using content)
      content
    }

  // The connection of a browser that shows the page's document, until the page shows as much (4.6). In the page's turn.
  @volatile private var awaited: RemoteLine | Null = null
  private var component: AbstractComponent | Null  = null
  private var begun                                = 0L // when the page was built
  private var loaded                               = 0L // when nothing was on its way any more that the page has asked for
  private val working                              = new AtomicInteger

  /** At the end of a turn, whether the page has got so far that its browser can have it. */
  private def look(): Unit = if (awaited != null && begun != 0 && !isEnded.get) {
    val now     = System.nanoTime()
    val loading = working.get > 0 || DocumentRender.find(component.nn) { case router: Router => router.loading.get }.contains(true)
    if (!loading && loaded == 0) loaded = now
    // What a list shows, for one, can depend on what only the browser knows. It does not wait long for that.
    val isThere = !loading && (now - loaded >= ShowsWithin.toNanos || DocumentRender.lengthOf(component.nn) * 10L >= before.served.get * 9L)
    if (isThere || now - begun >= LoadsWithin.toNanos) {
      val line = awaited.nn
      awaited = null
      component = null
      run(attach(line, 0))
    }
  }

  def work(): Subscription = {
    working.incrementAndGet()
    Subscription.onClose { val _ = working.decrementAndGet() }
  }

  /** What the user entered is there, and the page does not show where: a window that is not open any more, for one. */
  private def tellUnclaimed(): Unit = if (memory.unclaimed.exists(_.startsWith("form "))) tell(RemoteWord(RemoteWord.Left))

  /** Says something to the browser that it does not need to hear if it is away. */
  def tell(word: RemoteWord): Unit = {
    val to = line
    if (to != null) to.send(word.text)
  }

  def keepOpen(): Subscription = {
    keptOpen.incrementAndGet()
    Subscription.onClose { val _ = keptOpen.decrementAndGet() }
  }

  /** The browser has had its answer. */
  def status(code: Int): Subscription = Subscription.empty

  /** The browser has hidden the page, behind another tab for one, or shows it again. */
  def hide(isHidden: Boolean): Unit = {
    val now = System.nanoTime()
    if (isHidden) hiddenSince = now
    else {
      hiddenSince = 0
      usedAt = now
    }
  }

  /** The browser comes for a file of the page's, or brings one. */
  def give(file: String, request: HttpServletRequest, response: HttpServletResponse): Unit = files.give(file, request, response)
  def take(file: String, request: HttpServletRequest, response: HttpServletResponse): Unit = files.take(file, request, response)

  /** The browser is back, over this connection, and has shown the batches up to `applied`. */
  def goOn(line: RemoteLine, applied: Int, isHidden: Boolean): Unit = {
    hide(isHidden)
    run(attach(line, applied))
  }

  private def attach(next: RemoteLine, applied: Int): Unit = {
    val welcome = RemoteWord(RemoteWord.Welcome, "page" -> name)
    next.send((if (before.lost.nonEmpty && applied == 0) RemoteWord(RemoteWord.Welcome, "page" -> name, "lost" -> before.lost) else welcome).text)
    keeper.again()
    try {
      connection = live.connect(applied)(batch => send(next, batch))
      val before = synchronized {
        val before = line
        line = next
        awaySince = 0
        before
      }
      if (before != null) before.goodbye(RemoteWord.Elsewhere)
      // It may have broken before it was this page's, and then nobody has told.
      if (next.isGone) leave(next)
    } catch {
      // Whoever names a batch that never was gets no page; the page stays as it is.
      case error: RemoteProtocolException =>
        RemoteLog.warning(s"$this keeps its connection: ${error.getMessage}")
        next.goodbye(RemoteWord.Protocol)
    }
  }

  /** At the end of a turn. */
  private def send(line: RemoteLine, batch: String): Unit =
    if (live.nodeCount <= settings.maxNodes) line.send(batch)
    else {
      RemoteLog.warning(s"$this has ${live.nodeCount} nodes, more than ${settings.maxNodes}, and ends.")
      end(RemoteWord.Limit)
    }

  /** What the browser said. Waits while there is too much of it. */
  def take(message: String, from: RemoteLine): Unit = {
    // One that only says what the browser has shown is not the user's.
    if (message.indexOf(',') > 0) usedAt = System.nanoTime()
    val weight = math.min(message.length + 256, MaxWaiting)
    room.acquire(weight)
    live.environment.dispatcher.execute { () =>
      try guarded(if (line eq from) live.receive(message))
      finally room.release(weight)
    }
  }

  /** This connection is gone. The page waits for another one. */
  def leave(from: RemoteLine): Unit =
    if (synchronized { val isMine = line eq from; if (isMine) { line = null; awaySince = System.nanoTime() }; isMine })
      run(if (line == null && connection != null) connection.nn.close())

  def end(reason: String): Unit =
    if (isEnded.compareAndSet(false, true)) {
      pages.remove(this)
      val last = if (line != null) line else awaited
      if (last != null) last.goodbye(reason)
      // Waits for the turn that a handler may have for long.
      val _ = Thread.ofVirtual().name("scala-ee-remote-end").start { () =>
        try
          live.environment.dispatcher.turn {
            try live.close()
            finally scope.close()
          }
        catch { case error: Throwable => RemoteLog.error(s"$this did not end as it should.", error) }
        finally files.close()
      }
    }

  // --- without the user -------------------------------------------------------------------------------------------------

  /** Since when nobody looks at the page, or 0. */
  def unseenSince: Long = if (hiddenSince != 0) hiddenSince else awaySince

  /** Whether the page can end now and be built again when the user is back. */
  def canPark: Boolean = !isParking.get && !isEnded.get && live.busySince == 0 && keptOpen.get == 0 && !files.isBusy

  def isGoing: Boolean = isParking.get || isEnded.get

  /** Ends the page until the user is back: its browser gets the page's state first. */
  def park(): Unit = if (isParking.compareAndSet(false, true)) run {
    keeper.take()
    end(RemoteWord.Parked)
  }

  /** The same before the server stops; `done` is called when the browser has what it needs. */
  def stop(done: () => Unit): Unit = {
    isParking.set(true)
    live.environment.dispatcher.execute { () =>
      try guarded { keeper.take(); end(RemoteWord.Stop) }
      finally done()
    }
  }

  /** Waits for the end of everything that waits for the page's turn now, and of what that has left for later
    * (`Remote.later`): the test kit's.
    */
  def settled(): Unit = for (_ <- 1 to 2) {
    val done = new CountDownLatch(1)
    live.environment.dispatcher.execute(() => done.countDown())
    val _ = done.await(10, TimeUnit.SECONDS)
  }

  /** The watcher comes by. */
  def look(now: Long): Unit = {
    val away = awaySince
    val busy = live.busySince
    if (away != 0 && now - away > settings.grace.toNanos) end(RemoteWord.Gone)
    if (!isSignedIn) end(RemoteWord.Login)
    files.look(now)
    val hidden = hiddenSince
    if ((hidden != 0 && now - hidden > hiddenFor.toNanos || now - usedAt > idleFor.toNanos) && away == 0 && canPark) park()
    if (busy == 0 || now - busy < settings.busyWarning.toNanos) isReported = false
    else if (!isReported) {
      isReported = true
      val stack = live.busyThread.fold("")(_.getStackTrace.take(StackDepth).map(line => s"\n\tat $line").mkString)
      RemoteLog.warning(s"$this has been busy for ${(now - busy) / 1000000000} s and answers nothing meanwhile.$stack")
    }
  }

  private def tellFailure(): Unit = {
    val now = System.nanoTime()
    val to  = line
    if (to != null && (toldFailure == 0 || now - toldFailure > FailureInterval)) {
      toldFailure = now
      to.send(RemoteWord(RemoteWord.Failed).text)
    }
  }

  private def run(task: => Unit): Unit = live.environment.dispatcher.execute(() => guarded(task))

  private def guarded(task: => Unit): Unit = if (!isEnded.get) {
    try task
    catch {
      case error: RemoteProtocolException =>
        RemoteLog.warning(s"$this ends: ${error.getMessage}")
        end(if (error.isTooLarge) RemoteWord.Large else RemoteWord.Protocol)
      case error: Throwable =>
        RemoteLog.error(s"$this cannot go on.", error)
        end(RemoteWord.Broken)
    }
  }
}

private[remote] object RemotePage {

  /** What a page begins with, of the one before it.
    *
    * @param entries  what that one had to keep
    * @param isKept   whether the browser has something of it
    * @param lost     `RemoteWord.AllOfIt` if that is of no use any more, `RemoteWord.SomeOfIt` if it is not all there was
    * @param isTold   whether the user is told what is back: not where the browser has shown the page before all the time
    * @param isHidden whether the browser shows the page behind something else
    * @param served   how many characters the document has that the browser shows meanwhile, if it is one with the page in it
    */
  final case class Before(entries: Seq[(String, String)], isKept: Boolean, lost: String, isTold: Boolean, isHidden: Boolean, served: Option[Int] = None)

  /** The characters that may wait for the page's thread. */
  final val MaxWaiting = 1024 * 1024

  /** Between two words about failures, in nanoseconds. */
  final val FailureInterval = 1000000000L

  final val StackDepth = 24

  /** How long a page may load until it gets into a browser that shows its document. */
  final val LoadsWithin = 3.seconds

  /** How long it may take from then on to show as much as the document. */
  final val ShowsWithin = 250.millis

  /** How long a page may take to show the forms that it has entries for. */
  final val AskedWithin = 3.seconds
}
