package com.anjunar.scalaee.remote.client.tests

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.remote.client.remoteView
import com.anjunar.scalaee.remote.client.tests.Client.{Tag, tag}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.{DocumentHead, HeadEntry}
import com.anjunar.scalaee.ui.remote.tests.ShellHead
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.router.{Route, Router, RouterConfig}
import org.scalajs.dom

import scala.concurrent.{ExecutionContext, Future}

/** An application that runs in the browser and has its own router, of which one route is an application of the server's
  * (docs/ARCHITECTURE.md 6.6): two routers and one address.
  */
object Shell {
  private given ExecutionContext = ExecutionContext.global

  def main(): Tag = new Tag("main")({
    val head = new DocumentHead
    DocumentHead.provide(head)
    head.push(HeadEntry.title("Shell"))
    val shown  = Property(0)
    val router = new Router(
      Seq(
        Route.view("/")(_ => page { title("Shell home"); tag("h2", "here") { text("Shell home") {} } }),
        Route.view("/other")(_ => page { title("Shell other"); tag("h2", "here") { text("Other") {} } }),
        Route.lasting("/routes/*") { _ =>
          shown.set(shown.get + 1)
          page(remoteView("/_remote/open/start"))
        },
        Route.lasting("/island")(_ => page(remoteView("/_remote/open/start"))),
        Route.lasting("/document")(_ => page(remoteView("/_remote/editors/start")))
      ),
      dom.window.location.pathname + dom.window.location.search + dom.window.location.hash,
      RouterConfig(basePath = "/shell")
    )
    Router.provide(router)
    ShellHead.connect(head)
    tag("p", "shell-address") { text(router.state.map(_.url)) {} }
    tag("p", "shell-shown") { text(shown.map(_.toString)) {} }
    tag("nav", "shell-nav") {
      link("shell-home", "/")
      link("shell-other", "/other")
      link("shell-list", "/routes/list")
      link("shell-row", "/routes/row/3")
    }
    tag("section", "shell-content") { DslLayer.child(router) {} }
  })

  private def link(id: String, to: String)(using AbstractComponent): Unit = {
    val _ = routerLink(to) { summon[com.anjunar.scalaee.ui.html.Anchor].setAttribute("id", id); text(id) {} }
  }

  private def title(value: String)(using component: AbstractComponent): Unit = DocumentHead.requireCurrent.bind(HeadEntry.title(value))

  private def page(content: AbstractComponent ?=> Unit): Future[AbstractComponent] = Future.successful(Route.component(content))
}
