package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.{DocumentServlet, PageHost, RemoteFilter}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets}
import com.anjunar.scalaee.ui.component.{AbstractComponent, PendingWork}
import com.anjunar.scalaee.ui.context.Context

import scala.concurrent.Promise
import scala.util.control.NonFatal

/** Pages that run on the server (docs/ARCHITECTURE.md): components of Scala EE UI whose handlers run where the data is, for
  * a browser that shows them over a WebSocket. The application needs no Scala.js.
  *
  * {{{
  * val info = Servlets.deployment
  * Remote.install(info, RemoteSettings().setTitle("Counter").setAnonymous(true)) { page => new Counter }
  * }}}
  */
object Remote {
  private[remote] val PageContext: Context[PageHost] = Context.create("RemotePage")

  /** Keeps the page of this component running for as long as the component is there, also when its tab is hidden and nobody
    * uses it: for a display on a wall, or for work whose end the user waits for. Every other page ends after a while
    * without its user, and is built again when the user is back (`RemoteSettings.hiddenFor`, `idleFor`).
    *
    * It does nothing in a page that is not Remote's.
    */
  def keepOpen()(using component: AbstractComponent): Unit =
    PageContext.inject.foreach(page => component.own(page.keepOpen()))

  /** Says what the server answers for the page of this component, for as long as the component is there: 404 where a record
    * does not exist, 410 where it has been removed, 403 where the user may not see it. Without it the answer is what the
    * page's `Router` says, the status of the route that is shown and 404 for an address that no route knows, and 200 for
    * every other page. It matters to who gets the document (`RemoteSettings.htmlFirst`), a search engine above all, and does
    * nothing in a page that its browser shows already.
    */
  def status(code: Int)(using component: AbstractComponent): Unit = {
    require(code >= 200 && code <= 599 && code / 100 != 3, s"A page is answered with a status from 200 on that sends nobody elsewhere, not $code.")
    PageContext.inject.foreach(page => component.own(page.status(code)))
  }

  /** Runs `work` in this component's page as soon as the current handler is done, unless the component is gone by then. What
    * asks a database or another service belongs here: a handler is a batch of changes, in which Scala EE ORM refuses to
    * load, and `work` is not.
    *
    * {{{
    * on("click") { _ =>
    *   isSaving.set(true)                 // the browser shows that at once
    *   Remote.later {
    *     customers.save(customer)
    *     isSaving.set(false)
    *   }
    * }
    * }}}
    *
    * It may wait. The page hears nothing of its user meanwhile, and no other page waits for it. What goes wrong goes the way
    * of a handler's failure. It may be called from any thread, by whoever has news for a page. A document that is written
    * waits for it.
    */
  def later(work: => Unit)(using component: AbstractComponent): Unit = {
    val environment = component.environment
    val done        = Promise[Unit]()
    PendingWork.of(component).foreach(_.await(done.future))
    val working     = PageContext.inject.map(_.work())
    environment.dispatcher.execute { () =>
      try if (!component.isDisposed) work
      catch { case NonFatal(error) => environment.errors.handle(error, "Remote.later") }
      finally {
        working.foreach(_.close())
        val _ = done.success(())
      }
    }
  }

  /** Adds an application's pages to a servlet deployment: the document, the player, and the WebSocket. What signs users in
    * is added to the deployment before, so that it is asked before.
    *
    * `content` makes the component of a page that a browser opens. It runs in the page's turn, as its handlers do.
    */
  def install(info: DeploymentInfo, settings: RemoteSettings = RemoteSettings())(content: PageRequest => AbstractComponent): RemotePages = {
    settings.check()
    val pages = new RemotePages(settings, content, () => info.maxEntitySize)
    RemoteFilter.of(info).add(info, pages)
    if (settings.documents) {
      val name = s"scala-ee-remote-${settings.name}"
      info.addServlet(Servlets.servlet(name, new DocumentServlet(pages)).addMapping(if (settings.path == "/") "/" else s"${settings.path}/*"))
    }
    pages
  }
}
