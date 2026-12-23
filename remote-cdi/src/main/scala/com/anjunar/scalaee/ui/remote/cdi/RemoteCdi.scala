package com.anjunar.scalaee.ui.remote.cdi

import com.anjunar.scalaee.cdi.context.{Contexts, SessionContextController, SessionState}
import com.anjunar.scalaee.cdi.inject.Instance
import com.anjunar.scalaee.servlet.cdi.CurrentRequest
import com.anjunar.scalaee.servlet.http.HttpServletRequest
import com.anjunar.scalaee.ui.cdi.{Cdi, RenderScopes}
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}
import com.anjunar.scalaee.ui.remote.RemoteScope
import com.anjunar.scalaee.websocket.Session

/** CDI in the pages of an application (docs/ARCHITECTURE.md 16.9), for a deployment with Scala EE Servlet's integration:
  *
  * {{{
  * @ApplicationScoped class Office(container: Instance[Any]) extends Pages {
  *   val ui = new RemoteUi(visit => new Desk(visit.url), RemoteSettings.default.withScope(new RemoteCdi(container)))
  * }
  *
  * @ServerEndpoint(value = "/ui", configurator = classOf[RemoteCdiHandshake])
  * class UiEndpoint(pages: Pages) extends RemoteEndpoint(pages.ui)
  * }}}
  *
  * A component injects as in every page, with `inject[T]`. A page is one request: its request-scoped beans live from its
  * beginning to its end, over every loss of the connection, and `HttpServletRequest` is the page's ([[PageRequest]]). The
  * session-scoped beans are those of the browser's HTTP session. Both are there in each of the page's turns, also in a
  * timer's and in what follows a `Future`.
  */
final class RemoteCdi(container: Instance[Any]) extends ((String, Session) => RemoteScope) {
  private val requests = Contexts.unbound(new RenderScopes(container))
  // It has no state, and the container keeps what it has given out until it ends: one for all pages.
  private lazy val sessions = container.select[SessionContextController].get

  def apply(url: String, connection: Session): RemoteScope =
    connection.userProperties.get(RemoteCdiHandshake.Key) match {
      case Some(known: RemoteCdiHandshake.Arrival) => within(new PageRequest(known.request, url), known.session)
      case _ => throw new IllegalStateException("The endpoint of a page with CDI needs @ServerEndpoint(…, configurator = classOf[RemoteCdiHandshake]).")
    }

  /** What surrounds the page's first answer, which `request` asks for: the same as later on the page that lives. Whoever
    * renders it closes the scope when that is done.
    *
    * {{{
    * val scope       = cdi.first(request)
    * val environment = scope.environment(UiServer.environment())
    * val page        = new Desk(url)
    * scope.provide(page)
    * try Await.result(UiServer.renderToStringAsync(environment)(page)(using environment.executionContext), 10.seconds)
    * finally scope.close()
    * }}}
    */
  def first(request: HttpServletRequest): RemoteScope =
    within(request, if (request.getSession(false).isEmpty) None else container.select[BrowserSession].get.state)

  private def within(request: HttpServletRequest, session: Option[SessionState]): RemoteScope = {
    val scope = requests.begin()
    try
      scope.run {
        container.select[CurrentRequest].get.request = request
        // It is the request's until that ends, and the session's beans live as long.
        session.foreach(sessions.attach)
      }
    catch {
      case error: Throwable =>
        scope.close()
        throw error
    }

    new RemoteScope {
      override def environment(base: UiEnvironment): UiEnvironment = scope.environment(base)
      override def provide(root: AbstractComponent): Unit          = Cdi.provide(container)(using root)
      override def close(): Unit                                   = scope.close()
    }
  }
}
