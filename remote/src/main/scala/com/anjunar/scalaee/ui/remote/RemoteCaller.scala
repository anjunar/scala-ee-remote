package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.servlet.http.HttpSession
import com.anjunar.scalaee.websocket.{HandshakeRequest, HandshakeResponse, ServerEndpointConfig}

/** Who asks for a page: the HTTP session of the browser, and the user who is signed in (docs/ARCHITECTURE.md 16.9). An
  * endpoint knows it from its connection's handshake, if that is read:
  *
  * {{{
  * @ServerEndpoint(value = "/ui", configurator = classOf[RemoteHandshake])
  * class UiEndpoint(ui: RemoteUi) extends RemoteEndpoint(ui)
  * }}}
  *
  * A page is given back to its caller alone. It ends with the session, and when somebody else signs in within the same one;
  * its browser then loads the document again and shows what the application answers by now.
  */
final case class RemoteCaller(session: Option[HttpSession], user: Option[String]) {

  /** Whether the user has signed out, or the session has ended by itself. */
  private[remote] def isGone: Boolean = session.exists { known =>
    try { val _ = known.lastAccessedTime; false }
    catch { case _: IllegalStateException => true }
  }

  /** How often the browser of a user who does something comes over a new connection, in milliseconds, or 0: what is said
    * over an old one does not keep a session alive, and the handshake is a request that does.
    */
  private[remote] def renewEvery: Int = session.map(_.maxInactiveInterval).filter(_ > 0).fold(0)(seconds => math.min(seconds * 1000L / 3, 300_000L).toInt)

  /** Whether `other` is somebody else who has signed in within the same session. */
  private[remote] def isReplacedBy(other: RemoteCaller): Boolean =
    session.nonEmpty && session == other.session && user.nonEmpty && other.user.nonEmpty && user != other.user
}

private[remote] object RemoteCaller {

  /** Where the handshake leaves it among the connection's properties, and the address that the browser has come from. */
  val Key        = "com.anjunar.scalaee.ui.remote.caller"
  val AddressKey = "com.anjunar.scalaee.ui.remote.address"
}

/** Reads from a connection's handshake who asks: the session, and the user that the application's security has set for the
  * request. One that knows its users in another way overrides [[user]], and one that knows where a browser comes from, [[address]].
  */
@reflect class RemoteHandshake extends ServerEndpointConfig.Configurator {

  protected def user(request: HandshakeRequest): Option[String] = request.userPrincipal.map(_.name)

  /** The address that the browser has come from, for [[RemoteSettings.withMaxPagesEach]]. A handshake of WebSocket does not know it, and so
    * there is none here; the one of `scala-ee-remote-cdi` has the request's. Behind a proxy it is in a header that the proxy sets, such as
    * `X-Forwarded-For`: read one only where nobody gets past the proxy, since a browser can send any.
    */
  protected def address(request: HandshakeRequest): Option[String] = None

  override def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit = {
    config.userProperties(RemoteCaller.Key) = RemoteCaller(request.httpSession, user(request))
    address(request).foreach(config.userProperties(RemoteCaller.AddressKey) = _)
  }
}
