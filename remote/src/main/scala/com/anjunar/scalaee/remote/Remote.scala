package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.{DocumentServlet, RemoteFilter}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets}
import com.anjunar.scalaee.ui.component.AbstractComponent

/** Pages that run on the server (docs/ARCHITECTURE.md): components of Scala EE UI whose handlers run where the data is, for
  * a browser that shows them over a WebSocket. The application needs no Scala.js.
  *
  * {{{
  * val info = Servlets.deployment
  * Remote.install(info, RemoteSettings().setTitle("Counter").setAnonymous(true)) { page => new Counter }
  * }}}
  */
object Remote {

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
