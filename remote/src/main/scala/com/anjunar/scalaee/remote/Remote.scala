package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.{DocumentServlet, RemoteFilter, RemotePage}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.context.Context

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
  private[remote] val PageContext: Context[RemotePage] = Context.create("RemotePage")

  /** Keeps the page of this component running for as long as the component is there, also when its tab is hidden and nobody
    * uses it: for a display on a wall, or for work whose end the user waits for. Every other page ends after a while
    * without its user, and is built again when the user is back (`RemoteSettings.hiddenFor`, `idleFor`).
    *
    * It does nothing in a page that is not Remote's.
    */
  def keepOpen()(using component: AbstractComponent): Unit =
    PageContext.inject.foreach(page => component.own(page.keepOpen()))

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
    * of a handler's failure. It may be called from any thread, by whoever has news for a page.
    */
  def later(work: => Unit)(using component: AbstractComponent): Unit = {
    val environment = component.environment
    environment.dispatcher.execute { () =>
      if (!component.isDisposed)
        try work
        catch { case NonFatal(error) => environment.errors.handle(error, "Remote.later") }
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
