package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.ui.browser.Engine
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}
import com.anjunar.scalaee.websocket.Session

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** One page that a browser asks for.
  *
  * @param url
  *   the address the browser shows: path, query and fragment
  * @param session
  *   the connection the browser asks over; what its handshake found out about the caller is in its `userProperties`. When
  *   the browser comes back after a loss, the page stays and the connection is another one.
  * @param caller
  *   who asks, as the endpoint says: a [[RemoteCaller]] where the handshake is read
  * @param environment
  *   the page's, whose `executionContext` continues its futures
  */
final class RemoteVisit private[remote] (val url: String, val session: Session, val caller: Any, val environment: UiEnvironment)

/** Pages that live on this server, each for one browser, which shows it and tells what its user does (docs/ARCHITECTURE.md
  * 16). `page` makes the page's component, the same that the server renders for the first answer:
  *
  * {{{
  * val ui = new RemoteUi(visit => new Document(visit.url, database))
  *
  * @ServerEndpoint("/ui")
  * class UiEndpoint(ui: RemoteUi) extends RemoteEndpoint(ui)
  * }}}
  *
  * The page's HTML names the program that shows it, [[RemoteClient]]. It has no line of the application's: what a handler
  * does happens here. Work on a database it leaves to [[RemoteUi.later]], and a route's loader does it on a thread pool of
  * its own.
  *
  * A `Property` belongs to one page, whose thread changes it. What several pages show together, each reads for itself, such
  * as from a live query.
  *
  * One for the application, shared by all of its endpoint's instances.
  */
final class RemoteUi(page: RemoteVisit => AbstractComponent, val settings: RemoteSettings = RemoteSettings.default) {
  private val pages            = new ConcurrentHashMap[String, RemotePage]
  private val shared           = new ConcurrentHashMap[String, RemoteUi.Shared]
  // How many pages count for somebody (`RemoteSettings.withMaxPagesEach`).
  private val counts           = new ConcurrentHashMap[Any, Integer]
  private val lock             = new Object
  private val longTexts        = new AtomicLong
  private var sweeping: Subscription | Null = null
  @volatile private var closed = false

  StartupLog.info(
    s"pages live on this server: at most ${settings.maxPages}, ${if (settings.maxPagesEach == Int.MaxValue) "as many for each caller" else s"${settings.maxPagesEach} for each caller"}, " +
      s"kept for ${settings.keepFor} without their browser, at most ${settings.mostEvents} events a second each, " +
      (if (settings.files.isEmpty) "without files" else s"files below ${settings.files}")
  )

  /** How many pages live, with and without a browser. */
  def size: Int = pages.size

  /** When the page is to come alive whose document is rendered now: at once for who is signed in, and for everybody else with the first sign
    * of them, so that who only reads costs nothing more. The more pages there are, the longer they wait: from four fifths of `maxPages` on
    * until somebody wants something of them.
    */
  def waking(isSignedIn: Boolean): Waking =
    if (isSignedIn && size < settings.maxPages) Waking.AtOnce
    else if (size < settings.maxPages * 4L / 5) Waking.OnSign
    else Waking.OnTouch

  /** Ends the pages of these callers, such as of a user who is locked out. Their browsers load the document again and show
    * what the application answers by then. The pages of a session that ends do so by themselves.
    */
  def end(whose: Any => Boolean): Unit = pages.values.asScala.foreach(page => if (whose(page.caller)) page.endSoon())

  /** Ends every page; none begins any more. For the stop of the server, before it closes its connections. */
  def close(): Unit = {
    if (!closed) StartupLog.info(s"$size pages end, and none begins any more")
    closed = true
    pages.values.asScala.toVector.foreach(_.end())
    lock.synchronized {
      if (sweeping != null) sweeping.nn.close()
      sweeping = null
    }
  }

  private[remote] def open(
      url: String,
      cookies: String,
      state: String,
      isShown: Boolean,
      session: Session,
      caller: Any,
      address: Option[String],
      connection: RemoteConnection
  ): Option[RemotePage] =
    if (closed || pages.size >= settings.maxPages || RemotePage.isGone(caller)) None
    else {
      caller match {
        case now: RemoteCaller => end { case before: RemoteCaller => before.isReplacedBy(now); case _ => false }
        case _                 => ()
      }
      val whose = settings.countedFor(caller, address)
      Option.when(whose.forall(count)) {
        val opened =
          try {
            val scope = settings.scope(url, session)
            val visit = new RemoteVisit(url, session, caller, scope.environment(settings.environment(url)))
            new RemotePage(this, Tokens.next(), visit, scope, cookies, state, isShown, whose, page)
          } catch { case error: Throwable => whose.foreach(discount); throw error }
        pages.put(opened.token, opened)
        sweepLater()
        opened.begin(connection)
        opened
      }
    }

  /** Counts one more page for `whose`, if they may have it. */
  private def count(whose: Any): Boolean = {
    var isFine = false
    counts.compute(whose, { (_, before) =>
      val now = if (before == null) 0 else before.intValue
      isFine = now < settings.maxPagesEach
      if (isFine) now + 1 else before
    })
    isFine
  }

  private def discount(whose: Any): Unit = { val _ = counts.computeIfPresent(whose, (_, before) => if (before.intValue > 1) before.intValue - 1 else null) }

  /** The page of that token, connected again: it lives, the caller is the same, and nothing is missing between `seen`, the
    * last message the browser got, and the first that the page still has.
    */
  private[remote] def resume(token: String, seen: Int, caller: Any, connection: RemoteConnection): Option[RemotePage] =
    Option(pages.get(token)).filter(found => found.caller == caller && found.resume(seen, connection))

  private[remote] def ended(page: RemotePage): Unit = {
    pages.remove(page.token)
    page.countedFor.foreach(discount)
    val _ = shared.values.removeIf(_.page eq page)
  }

  /** Gives something of a page's an address that nobody can guess, until it is closed or the page ends: a file has one. */
  private[remote] def share(page: RemotePage, what: Any): (String, Subscription) = {
    if (settings.files.isEmpty) throw new IllegalStateException("Files need RemoteSettings.withFiles, and the servlet RemoteFiles there.")
    val name = Tokens.next()
    shared.put(name, new RemoteUi.Shared(page, what))
    s"${settings.files}/$name" -> Subscription.onClose { val _ = shared.remove(name) }
  }

  private[remote] def sharedAs(name: String): Option[RemoteUi.Shared] = Option(shared.get(name))

  /** What a page has of long texts, or a connection of a message on its way, of the room that there is for those of all. It has some for
    * itself, so that nobody who fills the rest keeps the others from what forms usually hold.
    */
  private[remote] final class TextRoom {
    private var taken = 0L

    /** Whether there is room for `characters`, instead of those before. */
    def holds(characters: Long): Boolean = {
      val more = math.max(0, characters - RemoteUi.OwnText) - taken
      // The longest message of a page alone always fits.
      val fits = longTexts.addAndGet(more) <= math.max(settings.mostText, 2L * settings.longestText) || more <= 0
      if (fits) taken += more else { val _ = longTexts.addAndGet(-more) }
      fits
    }
  }

  /** While pages live, those are ended that nobody came back to or whose session has ended, and connections closed that
    * nothing is heard from.
    */
  private def sweepLater(): Unit = lock.synchronized {
    if (sweeping == null && !closed) sweeping = Engine.after(RemoteUi.SweepEvery) {
      pages.values.asScala.toVector.foreach(_.sweep())
      lock.synchronized { sweeping = null }
      if (!pages.isEmpty) sweepLater()
    }
  }
}

object RemoteUi {
  private val SweepEvery = 2.seconds

  /** So many characters of long texts each page has room for, however many the others have. */
  private final val OwnText = 64 * 1024

  /** Something of a page's that is asked for by HTTP. */
  private[remote] final class Shared(val page: RemotePage, val what: Any)

  /** Runs `body` in the next turn of `component`'s page, once the current handler is done, unless the component is gone
    * by then. For two things:
    *
    *   - Work that waits, on a database or another service. A handler runs in a batch (9.4), in which nothing may wait and
    *     Scala EE ORM refuses to load; this is outside of it. What the handler changed before is shown meanwhile, such as
    *     a button that is disabled. The page's other events wait for the work, and no other page does.
    *   - News from outside, on a thread of its own, such as a live query's.
    *
    * {{{
    * onClick { _ =>
    *   saving.set(true)
    *   later {
    *     database.session(Session.current.save(task))
    *     saving.set(false)
    *   }
    * }
    * }}}
    *
    * A failure goes to the page's error handler.
    */
  def later(body: => Unit)(using component: AbstractComponent): Unit = {
    val environment = component.environment
    environment.dispatcher.execute { () =>
      if (!component.isDisposed)
        try body
        catch { case NonFatal(error) => environment.errors.handle(error, "later") }
    }
  }
  /** The page of `component` goes on while nobody uses it, until the component is gone or this is closed: it plays music, or shows what
    * happens just now to somebody who only looks. In a first answer it means nothing.
    */
  def keepOpen()(using component: AbstractComponent): Subscription =
    RemotePage.of(component).fold(Subscription.onClose(()))(page => component.own(page.keepOpen()))
}
