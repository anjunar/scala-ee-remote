package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.{DocumentServlet, RemoteFilter, RemotePage}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.context.Context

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
