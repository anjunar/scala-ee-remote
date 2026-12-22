package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.ui.browser.{EventRule, UrlScope}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.component.AbstractComponent.own
import com.anjunar.scalaee.ui.forms.Input
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.{DocumentHead, HeadEntry}
import com.anjunar.scalaee.ui.router.{Route, Router, RouterConfig}
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.statement.foreach
import com.anjunar.scalaee.ui.viewport.Viewport
import com.anjunar.scalaee.ui.viewport.Viewport.viewport

import scala.concurrent.Future
import scala.concurrent.duration.*

/** An application of several pages below `home`, for what has to do with the address (docs/ARCHITECTURE.md 6.6): a long
  * list that comes a moment later, a page for each of its rows, one that keeps its component, one that forwards.
  */
object TestRoutes {
  def main(home: String, address: String): Tag = new Tag("main")({
    val router = new Router(routes(home), address, RouterConfig(basePath = home))(using summon[Tag].environment.dispatcher.executionContext)
    Router.provide(router)
    tag("p", "address") { text(router.state.map(_.url)) {} }
    tag("nav") {
      link("home", "/")
      link("list", "/list")
      link("end", "/list#end")
      link("steps", "/steps/one")
      link("old", "/old")
      link("missing", "/missing")
      link("windows", "/windows")
      tag("a", "plain", "href" -> "#here") { text("a place here") {} }
      tag("a", "out", "href" -> "/count") { text("elsewhere") {} }
    }
    tag("section", "content") { com.anjunar.scalaee.ui.dsl.DslLayer.child(router) {} }
  })

  private def link(id: String, to: String)(using AbstractComponent): Unit = {
    val _ = routerLink(to) { summon[com.anjunar.scalaee.ui.html.Anchor].setAttribute("id", s"to-$id"); text(id) {} }
  }

  private def title(value: String)(using component: AbstractComponent): Unit =
    DocumentHead.requireCurrent.bind(HeadEntry.title(value))

  private def page(content: AbstractComponent ?=> Unit): Future[AbstractComponent] = Future.successful(Route.component(content))

  private def routes(home: String): Seq[Route] = Seq(
    Route.view("/")(_ => page(tag("h1") { text("Home") {} })),
    Route.view("/list")(_ => page {
      title("List")
      DocumentHead.requireCurrent.bind(HeadEntry.meta("description", "A long list"))
      tag("h1") { text("List") {} }
      val rows = ListProperty[Int]()
      own(summon[AbstractComponent].environment.dispatcher.schedule(150.millis) { (1 to 200).foreach(rows.add) })
      foreach(rows) { row =>
        tag("p") { val _ = routerLink(s"/row/$row") { summon[com.anjunar.scalaee.ui.html.Anchor].setAttribute("id", s"row-$row"); text(s"Row $row") {} } }
      }
      tag("p", "end") { text("The end") {} }
    }),
    Route.view("/row/:row")(context => page {
      val row = context.pathParams("row")
      title(s"Row $row")
      tag("h1") { text(s"Row $row") {} }
      tag("form", "form") {
        on("submit", EventRule.prevent) { _ => Router.current.get.navigate("/list", replace = true) }
        val _ = input("name", standalone = true) { summon[Input].setAttribute("id", "name") }
        tag("button", "save") { text("save") {} }
      }
      tag("button", "done", "type" -> "button") { on("click")(_ => Router.current.get.back("/list")); text("done") {} }
    }),
    Route.view("/windows")(_ => page {
      val _ = viewport {
        val saved = Property("nothing")
        tag("h1") { text("Windows") {} }
        tag("p", "saved") { text(saved) {} }
        tag("button", "open", "type" -> "button") {
          on("click") { _ =>
            lazy val shown: Viewport.WindowConf = Viewport.addWindow(Viewport.WindowConf("New", 400, 300) {
              tag("form", "window-form") {
                val name = input("name", standalone = true) { summon[Input].setAttribute("id", "window-name") }
                on("submit", EventRule.prevent) { _ => saved.set(s"${name.value.get}"); Viewport.closeWindow(shown) }
                tag("button", "window-save") { text("Save") {} }
              }
            })
            shown.title = "A window"
            Viewport.notify("Opened")
          }
          text("open") {}
        }
      }
    }),
    Route.view("/old") { _ =>
      // Sooner than the page that asked is there: no entry of its own remains.
      page { tag("h1") { text("Old") {} }; own(summon[AbstractComponent].environment.dispatcher.schedule(1.milli)(Router.current.get.navigate("/row/7", replace = true))) }
    },
    Route.lasting("/steps/*") { _ =>
      page {
        title("Steps")
        val count = Property(0)
        val shown = Property("")
        own(UrlScope.current.get.changes.get.observe(shown.set))
        tag("h1") { text(shown) {} }
        tag("p", "kept") { text(count.map(_.toString)) {} }
        tag("button", "more", "type" -> "button") { on("click")(_ => count.set(count.get + 1)); text("more") {} }
        tag("button", "next", "type" -> "button") {
          on("click")(_ => UrlScope.current.get.navigate(s"$home/steps/two?after=${count.get}", replace = false))
          text("next") {}
        }
      }
    }
  )
}
