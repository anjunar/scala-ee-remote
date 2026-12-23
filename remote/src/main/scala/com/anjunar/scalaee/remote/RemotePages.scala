package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.*
import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpSession}
import com.anjunar.scalaee.ui.component.AbstractComponent

import java.util.concurrent.{ConcurrentHashMap, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import scala.jdk.CollectionConverters.*

/** The open pages of an application (docs/ARCHITECTURE.md 5): what `Remote.install` returns. */
final class RemotePages private[remote] (
    private[remote] val settings: RemoteSettings,
    private[remote] val content: PageRequest => AbstractComponent,
    private[remote] val mostAtOnce: () => Long
) {
  private[remote] val tickets = new Tickets(settings.name)
  private[remote] val forms   = new JsonForms(settings.formMapper)
  private[remote] val states  = {
    if (settings.secrets.isEmpty)
      RemoteLog.warning(s"The application '${settings.name}' has no secret (RemoteSettings.setSecretFile): a restart loses what its users have entered and not saved.")
    new PageStates(settings.name, if (settings.secrets.isEmpty) Seq(RemoteRandom.bytes(PageStates.SecretLength)) else settings.secrets, settings.stateLifetime)
  }
  private val pages           = new ConcurrentHashMap[String, RemotePage]
  private val lines           = ConcurrentHashMap.newKeySet[RemoteLine]
  private val isWatched       = new AtomicBoolean
  @volatile private var isStopped = false

  /** How many pages are open, those included whose browser is away for the moment. */
  def size: Int = pages.size

  /** How many of them a browser shows. */
  def connected: Int = all.count(_.isConnected)

  /** Ends the pages of an HTTP session, for a logout that keeps the session. They end by themselves when it does. */
  def end(session: HttpSession): Unit = RemoteFilter.nameOf(session).foreach(end)

  /** Ends every page of a user's, wherever it is open. */
  def endUser(user: String): Unit = all.filter(_.owner.user.contains(user)).foreach(_.end(RemoteWord.Login))

  /** Ends every page and takes no other. The browsers get what they need to go on where they are, and try to reach the
    * server again. The deployment does it when it stops.
    */
  def stop(): Unit = {
    isStopped = true
    val open = all
    val left = new CountDownLatch(open.size)
    open.foreach(_.stop(() => left.countDown()))
    // One that is busy has no time left.
    if (!left.await(RemotePages.StopWithin, TimeUnit.MILLISECONDS)) all.foreach(_.end(RemoteWord.Stop))
    lines.asScala.foreach(_.goodbye(RemoteWord.Stop))
  }

  private def all: Seq[RemotePage] = pages.values.asScala.toSeq

  private[remote] def end(session: String): Unit = all.filter(_.owner.session.contains(session)).foreach(_.end(RemoteWord.Login))

  // --- who may come -----------------------------------------------------------------------------------------------------

  /** Whose pages this request can open, if any. Where somebody else has signed in with the same session since, the pages
    * of the one before end.
    */
  private[remote] def owner(request: HttpServletRequest): Option[Owner] = {
    val user = settings.user(request)
    Option.when(user.nonEmpty || settings.anonymous) {
      val owner = Owner(request.getSession(false).map(RemoteFilter.nameFor), user)
      if (owner.session.nonEmpty && user.nonEmpty)
        all.filter(page => page.owner.session == owner.session && page.owner.user.exists(_ != user.get)).foreach(_.end(RemoteWord.Login))
      owner
    }
  }

  /** What the player needs to know before it can say hello. */
  private[remote] def start(request: HttpServletRequest, owner: Owner): String = start(request, owner, Waking.AtOnce)

  /** Without a ticket for a page that does not come alive at once: the player gets one when it does. `more` is for a
    * document with the page in it.
    */
  private[remote] def start(request: HttpServletRequest, owner: Owner, waking: Waking, more: (String, String | Int)*): String = {
    val texts = settings.texts(language(request))
    // A session that ends by itself is asked for three times in its life at least.
    val session = request.getSession(false).fold(0)(_.maxInactiveInterval)
    Markup.json((Seq[(String, String | Int | Map[String, String])](
      "socket"  -> s"${request.contextPath}${RemoteFilter.Prefix}/${settings.name}/socket",
      "again"   -> s"${request.contextPath}${RemoteFilter.Prefix}/${settings.name}/start",
      "alive"   -> s"${request.contextPath}${RemoteFilter.Prefix}/${settings.name}/alive",
      "every"   -> (if (session <= 0) 0 else math.min(session * 1000L / 3, RemotePages.AliveAtMost).toInt),
      "styles"  -> s"${request.contextPath}${RemoteFilter.Prefix}/${PlayerFiles.styles.name}",
      "latency" -> settings.latency.toMillis.toInt,
      "most"    -> settings.maxMessageSize,
      "texts"   -> Map(
        "lost" -> texts.lost, "failed" -> texts.failed, "gone" -> texts.gone, "broken" -> texts.broken, "login" -> texts.login,
        "limit" -> texts.limit, "busy" -> texts.busy, "large" -> texts.large, "reload" -> texts.reload, "lostEntries" -> texts.lostEntries, "openEntries" -> texts.openEntries
      )
    ) :+ (waking match {
      case Waking.AtOnce  => "ticket" -> tickets.issue(owner)
      case Waking.OnSign  => "wake" -> RemoteWord.OnSign
      case Waking.OnTouch => "wake" -> RemoteWord.OnTouch
      case Waking.Never   => "wake" -> RemoteWord.Never
    }) :++ more)*)
  }

  /** When a page of somebody who is not signed in comes alive at this moment, if `waking` is what the application says: the
    * more pages there are, the more they want to be asked.
    */
  private[remote] def underLoad(waking: Waking): Waking = waking match {
    case Waking.OnSign if size >= settings.maxPages * RemotePages.LoadedFrom => Waking.OnTouch
    case Waking.AtOnce if size >= settings.maxPages                         => Waking.OnTouch
    case other                                                              => other
  }

  /** The first of the languages the player speaks that the browser wants. */
  private[remote] def language(request: HttpServletRequest): String =
    request.locales.map(_.toString).flatMap(tag => Seq(tag, tag.takeWhile(_ != '-'))).find(settings.texts.contains)
      .getOrElse(if (settings.texts.contains("en")) "en" else settings.texts.keys.min)

  // --- pages ------------------------------------------------------------------------------------------------------------

  /** Opens a page, or says why it cannot. */
  private[remote] def open(owner: Owner, request: PageRequest, scope: PageRequest => RemoteScope, before: RemotePage.Before, line: RemoteLine): Either[String, RemotePage] = synchronized {
    if (isStopped) Left(RemoteWord.Stop)
    else if (size >= settings.maxPages) {
      RemoteLog.warning(s"The application '${settings.name}' has ${settings.maxPages} pages open and takes no other.")
      Left(RemoteWord.Busy)
    } else if ((owner.session.nonEmpty || owner.user.nonEmpty) && !makeRoom(owner)) Left(RemoteWord.Limit)
    else if (!request.session.forall(RemoteFilter.isAlive)) Left(RemoteWord.Login)
    else
      try {
        val within = scope(request)
        val page   =
          try new RemotePage(RemoteRandom.name(), owner, request, within, this, before)
          catch { case error: Throwable => within.close(); throw error }
        pages.put(page.name, page)
        page.open(line)
        Right(page)
      } catch {
        case error: Exception =>
          RemoteLog.error(s"The application '${settings.name}' cannot open a page.", error)
          Left(RemoteWord.Broken)
      }
  }

  /** Whether this owner can have one more: of too many, the one goes that nobody has looked at for the longest time. */
  private def makeRoom(owner: Owner): Boolean = {
    val theirs = all.filter(page => page.owner == owner && !page.isGoing)
    theirs.size < settings.maxPagesPerSession || {
      val unseen = theirs.filter(page => page.unseenSince != 0 && page.canPark)
      unseen.minByOption(_.unseenSince).foreach(_.park())
      unseen.nonEmpty
    }
  }

  /** The page of this name, if it is this owner's. */
  private[remote] def find(name: String, owner: Owner): Option[RemotePage] = Option(pages.get(name)).filter(page => page.owner == owner && !page.isGoing)

  private[remote] def remove(page: RemotePage): Unit = { val _ = pages.remove(page.name) }

  // --- connections ------------------------------------------------------------------------------------------------------

  private[remote] def add(line: RemoteLine): Unit = {
    lines.add(line)
    if (isWatched.compareAndSet(false, true)) { val _ = Thread.ofVirtual().name(s"scala-ee-remote-${settings.name}").start(() => watch()) }
    if (isStopped) line.goodbye(RemoteWord.Stop)
  }

  private[remote] def remove(line: RemoteLine): Unit = { val _ = lines.remove(line) }

  /** Once a second: who has gone and not come back, who does not say hello or anything, and what takes too long. It never
    * waits for a page.
    */
  private def watch(): Unit =
    while (!isStopped) {
      Thread.sleep(1000)
      val now = System.nanoTime()
      lines.asScala.foreach(line => safely(line.look(now)))
      all.foreach(page => safely(page.look(now)))
    }

  /** One that fails keeps the watcher from none of the others. */
  private def safely(look: => Unit): Unit =
    try look
    catch { case error: Exception => RemoteLog.error(s"The watcher of the application '${settings.name}' failed.", error) }
}

private object RemotePages {

  /** The part of `maxPages` from which on a document waits until its user touches something. */
  final val LoadedFrom = 0.8

  /** How often the player says at the most that its user is there, in milliseconds. */
  final val AliveAtMost = 5L * 60 * 1000

  /** How long a server that stops waits for its pages, in milliseconds. */
  final val StopWithin = 2000L
}
