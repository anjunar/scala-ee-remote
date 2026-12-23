package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.remote.{PageRequest, RemotePages, RemoteScope}
import com.anjunar.scalaee.ui.remote.LivePage
import com.anjunar.scalaee.websocket.*

/** The connection of a browser window (docs/ARCHITECTURE.md 5.1), for Scala EE WebSocket: one object per connection. What
  * it does is `RemoteLine`'s.
  */
@ServerEndpoint(value = "/_remote/{application}/socket", configurator = classOf[RemoteHandshake])
final class RemoteSocket {
  private var line: RemoteLine | Null = null

  @OnOpen
  def opened(session: Session): Unit = {
    val caller = session.userProperties(RemoteHandshake.Key).asInstanceOf[RemoteHandshake.Caller]
    line = new RemoteLine(session, caller)
  }

  // One of the browser's parts, whose characters may have three bytes.
  @OnMessage(maxMessageSize = 524288)
  def received(message: String): Unit = if (line != null) line.nn.received(message)

  @OnClose
  def closed(): Unit = if (line != null) line.nn.closed()

  /** A connection that breaks is nothing to report: the browser comes back. */
  @OnError
  def failed(error: Throwable): Unit = RemoteLog.debug(s"A connection failed: $error")
}

/** Tells the endpoint who calls: what `RemoteFilter`, through which the handshake came, has found out. */
@reflect final class RemoteHandshake extends ServerEndpointConfig.Configurator {
  override def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit = {
    val caller = RemoteHandshake.caller.get
    if (caller == null)
      throw new IllegalStateException("The deployment's WebSocket endpoints are installed before Remote; call Remote.install first.")
    config.userProperties.update(RemoteHandshake.Key, caller)
  }
}

private[remote] object RemoteHandshake {
  final val Key = "com.anjunar.scalaee.remote.caller"

  final class Caller(val pages: RemotePages, val owner: Owner, val arrival: PageHttpRequest.Arrival, val scope: PageRequest => RemoteScope)

  /** While the handshake is on its way through the deployment's filters, on this thread. */
  val caller: ThreadLocal[Caller | Null] = new ThreadLocal[Caller | Null]

  /** Takes the caller in place of the WebSocket: the test kit's, around a request of its own on this thread. */
  val taker: ThreadLocal[(Caller => Unit) | Null] = new ThreadLocal[(Caller => Unit) | Null]
}

/** A connection, before and after it has a page. `received` and `closed` come one at a time. */
private[remote] final class RemoteLine(session: Session, caller: RemoteHandshake.Caller) {
  import RemoteLine.*

  private val pages                           = caller.pages
  private val settings                        = pages.settings
  private val opened                          = System.nanoTime()
  @volatile private var heard                 = opened
  @volatile private var page: RemotePage | Null = null
  @volatile private var isOver                = false
  @volatile private var isClosed              = false
  private var allowance: Double               = 2.0 * settings.maxMessagesPerSecond
  private var counted                         = opened
  private var parts: java.lang.StringBuilder | Null = null // of a message that is longer than one of the socket's

  pages.add(this)

  def received(message: String): Unit = if (!isOver) {
    slowDown()
    if (message.startsWith(RemoteWord.Part)) {
      add(message)
      // The browser waits for an answer, and the whole may take long on a slow line.
      if (!isOver) send(RemoteWord.Pong)
    } else if (message.startsWith(RemoteWord.LastPart)) {
      add(message)
      val whole = parts
      parts = null
      if (!isOver) take(whole.toString)
    } else if (parts != null) refuse("a message among the parts of another")
    else take(message)
  }

  private def add(part: String): Unit = {
    if (parts == null) parts = new java.lang.StringBuilder
    if (isShort(parts.nn.length + part.length)) { val _ = parts.nn.append(part, 1, part.length) }
  }

  private def isShort(length: Int): Boolean = {
    val isShort = length <= settings.maxMessageSize
    if (!isShort) {
      RemoteLog.warning(s"A browser says more to the application '${settings.name}' than ${settings.maxMessageSize} characters at once, and its page ends.")
      if (page == null) goodbye(RemoteWord.Large) else page.nn.end(RemoteWord.Large)
    }
    isShort
  }

  private def take(message: String): Unit =
    if (!isShort(message.length)) ()
    else if (RemoteWord.isPage(message)) {
      if (page == null) refuse("a page's message before the hello") else page.nn.take(message, this)
    } else {
      val word = RemoteWord.parse(message)
      word.word match {
        case RemoteWord.Ping => send(RemoteWord.Pong)
        case RemoteWord.Hello if page == null => greet(word)
        case RemoteWord.Hidden if page != null  => page.nn.hide(true)
        case RemoteWord.Visible if page != null => page.nn.hide(false)
        case RemoteWord.Bye if page != null     => leave()
        case _                                => refuse("a word that does not belong here")
      }
    }

  /** Whether the connection has ended, before `RemotePage.leave` hears of it. */
  def isGone: Boolean = isClosed

  def closed(): Unit = {
    isOver = true
    isClosed = true
    pages.remove(this)
    if (page != null) page.nn.leave(this)
  }

  /** Sends, unless the connection is gone; what does not arrive goes over the next one. */
  def send(message: String): Unit = { val _ = session.sendText(message) }

  /** The last word. */
  def goodbye(reason: String): Unit = {
    isOver = true
    send(RemoteWord(RemoteWord.Goodbye, "reason" -> reason).text)
    session.close()
  }

  /** The watcher comes by. */
  def look(now: Long): Unit =
    if (page == null && now - opened > HelloWithin) session.close(CloseReason(CloseCodes.ViolatedPolicy, "no hello"))
    else if (now - heard > SilentAfter) session.close(CloseReason(CloseCodes.GoingAway, "silent"))

  private def leave(): Unit = {
    isOver = true
    page.nn.end(RemoteWord.Gone)
  }

  private def refuse(why: String): Unit = {
    RemoteLog.debug(s"The application '${settings.name}' ends a connection: $why.")
    goodbye(RemoteWord.Protocol)
  }

  // Whoever says more than anybody types is read later, and the network holds back what comes after.
  private def slowDown(): Unit = {
    val now = System.nanoTime()
    heard = now
    allowance = math.min(2.0 * settings.maxMessagesPerSecond, allowance + (now - counted) / 1e9 * settings.maxMessagesPerSecond) - 1
    counted = now
    if (allowance < 0) Thread.sleep(math.max(1L, (-allowance * 1000 / settings.maxMessagesPerSecond).toLong))
  }

  // --- the hello --------------------------------------------------------------------------------------------------------

  private def greet(hello: RemoteWord): Unit =
    if (hello("version") != RemoteLine.Version) goodbye(RemoteWord.Version)
    else if (!pages.tickets.isValid(hello("ticket"), caller.owner)) goodbye(RemoteWord.Ticket)
    else {
      val found    = if (hello("page").isEmpty) None else pages.find(hello("page"), caller.owner)
      val isHidden = hello("hidden").nonEmpty
      if (found.nonEmpty) {
        val applied = hello("applied").toIntOption.getOrElse(-1)
        if (applied < 0) refuse("a hello that does not say what was shown")
        else {
          page = found.get
          found.get.goOn(this, applied, isHidden)
        }
      } else {
        // Also for one that shows a page which has ended: it is built again, and the browser puts it in the other's place.
        val request = read(hello)
        if (request.isEmpty) refuse("a hello that says what cannot be")
        else pages.open(caller.owner, request.get, caller.scope, before(hello, request.get.address, isHidden), this) match {
          case Right(opened) => page = opened
          case Left(reason)  => goodbye(reason)
        }
      }
    }

  private def before(hello: RemoteWord, address: String, isHidden: Boolean): RemotePage.Before = {
    val state = hello("state")
    val read  = if (state.isEmpty) PageStates.Reading.Foreign else pages.states.read(state, caller.owner.user)
    val (entries, lost) = read match {
      case PageStates.Reading.Found(state) if state.address == PageRequest.path(address) => (state.entries, if (state.isAll) "" else RemoteWord.SomeOfIt)
      case PageStates.Reading.Lost                                                       => (Nil, RemoteWord.AllOfIt)
      case _                                                                             => (Nil, "")
    }
    RemotePage.Before(entries, isKept = state.nonEmpty, lost, isTold = hello("page").isEmpty, isHidden, hello("served").toIntOption.map(math.max(0, _)))
  }

  private def read(hello: RemoteWord): Option[PageRequest] = {
    val home    = caller.arrival.contextPath + (if (settings.path == "/") "" else settings.path)
    val address = if (hello("address").isEmpty) (if (home.isEmpty) "/" else home) else hello("address")
    val size    = hello("window").split('x').map(_.toIntOption.getOrElse(-1))
    Option.when(
      LivePage.isAddress(address) && hello("language").matches("[A-Za-z0-9-]{0,64}") &&
        hello("zone").matches("[A-Za-z0-9_+/:-]{0,64}") && size.length == 2 && size.forall(side => side >= 0 && side <= 1000000)
    )(new PageRequest(
      address, hello("language"), hello("zone"), size(0), size(1), caller.owner.user, caller.arrival.session, new PageHttpRequest(caller.arrival, address)
    ))
  }
}

private[remote] object RemoteLine {

  /** Of the connection's words and of the page's messages. */
  val Version: String = s"${RemoteVersion.Connection}.${LivePage.Version}"

  /** In nanoseconds, as the others. */
  final val HelloWithin = 10L * 1000000000L

  /** The player says something every 25 seconds, and a browser that keeps it in the background lets it once a minute. */
  final val SilentAfter = 150L * 1000000000L
}
