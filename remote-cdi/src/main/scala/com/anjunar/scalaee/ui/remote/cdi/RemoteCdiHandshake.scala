package com.anjunar.scalaee.ui.remote.cdi

import com.anjunar.scalaee.cdi.context.{Initialized, SessionScoped, SessionState}
import com.anjunar.scalaee.cdi.event.Observes
import com.anjunar.scalaee.cdi.inject.Singleton
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.servlet.cdi.CurrentRequest
import com.anjunar.scalaee.servlet.http.HttpServletRequest
import com.anjunar.scalaee.ui.remote.RemoteHandshake
import com.anjunar.scalaee.websocket.{HandshakeRequest, HandshakeResponse, ServerEndpointConfig}

/** A [[RemoteHandshake]] that keeps the request and the session's context for the page as well, which [[RemoteCdi]] needs.
  * The request's contexts are active while it is asked.
  */
@reflect class RemoteCdiHandshake(current: CurrentRequest, browser: BrowserSession) extends RemoteHandshake {

  /** The request's, which is the browser's also behind a proxy where the server knows it (Scala EE HTTP's `ProxyPeerAddressHandler`). */
  override protected def address(request: HandshakeRequest): Option[String] = Option(current.request.remoteAddr).filter(_.nonEmpty)

  override def modifyHandshake(config: ServerEndpointConfig, request: HandshakeRequest, response: HandshakeResponse): Unit = {
    super.modifyHandshake(config, request, response)
    config.userProperties(RemoteCdiHandshake.Key) =
      new RemoteCdiHandshake.Arrival(current.request, if (request.httpSession.isEmpty) None else browser.state)
  }
}

private object RemoteCdiHandshake {
  val Key = "com.anjunar.scalaee.ui.remote.arrival"

  final class Arrival(val request: HttpServletRequest, val session: Option[SessionState])
}

/** The state of the session's context that is active, by which a page is a part of the session. The container tells it
  * once, when the session begins.
  */
trait BrowserSession {
  def state: Option[SessionState]
  def begin(state: SessionState): Unit
}

@SessionScoped class BrowserSessionState extends BrowserSession {
  @volatile private var begun: Option[SessionState] = None

  def state: Option[SessionState]      = begun
  def begin(state: SessionState): Unit = begun = Some(state)
}

@Singleton class BrowserSessions {
  def began(@Observes @Initialized(classOf[SessionScoped]) state: SessionState, session: BrowserSession): Unit = session.begin(state)
}
