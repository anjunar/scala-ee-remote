package com.anjunar.scalaee.remote.cdi

import com.anjunar.scalaee.cdi.context.{Contexts, RequestContextController, SessionContextController, SessionRequest, SessionState}
import com.anjunar.scalaee.cdi.inject.Instance
import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.remote.{PageRequest, RemoteScope, RemoteScopes}
import com.anjunar.scalaee.servlet.cdi.CurrentRequest
import com.anjunar.scalaee.servlet.http.HttpServletRequest
import com.anjunar.scalaee.ui.cdi.Cdi
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiDispatcher, UiEnvironment}

import scala.concurrent.ExecutionContext
import scala.concurrent.duration.FiniteDuration

/** CDI in the pages of an application (docs/ARCHITECTURE.md 7.4), for a deployment that has `scala-ee-servlet-cdi`:
  *
  * {{{
  * Remote.install(info, RemoteSettings().setScopes(RemoteCdi(container)))(page => new Customers)
  * }}}
  *
  * A component injects as elsewhere, with `inject[T]`. A page is one request: its request-scoped beans begin with it and
  * live until it ends, and the bean `HttpServletRequest` is the page's (`PageRequest.http`). The session-scoped beans are
  * those of the browser's HTTP session. Both are active in every turn of the page, a timer's and a call's answer among
  * them.
  */
final class RemoteCdi private (container: Instance[Any]) extends RemoteScopes {
  def arrive(request: HttpServletRequest): PageRequest => RemoteScope = {
    val state = if (request.getSession(false).isEmpty) None else container.select[BrowserSession].get.state
    page => new PageScope(container, state, page)
  }
}

object RemoteCdi {
  def apply(container: Instance[Any]): RemoteCdi = new RemoteCdi(container)
}

private final class PageScope(container: Instance[Any], state: Option[SessionState], page: PageRequest) extends RemoteScope {
  private val session: Option[SessionRequest]      = state.map(container.select[SessionContextController].get.enter)
  private val controller: RequestContextController = container.select[RequestContextController].get
  @volatile private var isClosed                   = false

  // The page is opened in a turn of its connection's, whose request, if it has one, is not the page's.
  private val request: Contexts.Snapshot =
    try
      Contexts.unbound {
        controller.activate()
        container.select[CurrentRequest].get.request = page.http
        Contexts.snapshot()
      }
    catch {
      case error: Throwable =>
        session.foreach(_.leave())
        throw error
    }

  /** The session last: the request's snapshot, taken without one, would unbind it. */
  private def run[T](body: => T): T =
    if (isClosed) body else request.run(if (session.isEmpty) body else session.get.run(body))

  override def environment(base: UiEnvironment): UiEnvironment =
    new UiEnvironment(new Scoped(base.dispatcher), base.errors, base.i18n, base.checkThreads)

  override def provide(component: AbstractComponent): Unit = Cdi.provide(container)(using component)

  override def close(): Unit = if (!isClosed) {
    isClosed = true
    try request.run(controller.deactivate())
    finally session.foreach(_.leave())
  }

  private final class Scoped(base: UiDispatcher) extends UiDispatcher {
    def isUiThread: Boolean                                           = base.isUiThread
    override def turn[A](body: => A): A                               = base.turn(run(body))
    def execute(task: () => Unit): Unit                               = base.execute(() => run(task()))
    def schedule(delay: FiniteDuration)(task: => Unit): Subscription  = base.schedule(delay)(run(task))
    def interval(period: FiniteDuration)(task: => Unit): Subscription = base.interval(period)(run(task))
    val executionContext: ExecutionContext                            = new ExecutionContext {
      def execute(runnable: Runnable): Unit     = base.executionContext.execute(() => run(runnable.run()))
      def reportFailure(cause: Throwable): Unit = base.executionContext.reportFailure(cause)
    }
  }
}
