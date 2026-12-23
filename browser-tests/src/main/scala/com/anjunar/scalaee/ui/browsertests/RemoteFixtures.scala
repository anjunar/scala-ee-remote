package com.anjunar.scalaee.ui.browsertests

import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.ui.browser.{EventRule, Keys}
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.dsl.DslLayer.render
import com.anjunar.scalaee.ui.forms.CheckboxInput.checkboxInput
import com.anjunar.scalaee.ui.forms.ComboBox.*
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.SelectInput.selectInput
import com.anjunar.scalaee.ui.forms.SelectOption
import com.anjunar.scalaee.ui.forms.TextAreaInput.textAreaInput
import com.anjunar.scalaee.ui.html.AttributeDsl.{id, id_=, lang, lang_=}
import com.anjunar.scalaee.ui.html.Body.body
import com.anjunar.scalaee.ui.html.Button.{button, buttonType}
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.EventDsl.{on, onClick}
import com.anjunar.scalaee.ui.html.Head.head
import com.anjunar.scalaee.ui.html.Heading.heading
import com.anjunar.scalaee.ui.html.Li.li
import com.anjunar.scalaee.ui.html.Paragraph.paragraph
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.Ul.ul
import com.anjunar.scalaee.ui.html.{AttributeDsl, DocumentHead, ElementComponent, HeadEntry, Html}
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.router.{At, Page, PageContract, Router, RouterConfig}
import com.anjunar.scalaee.ui.ssr.UiServer
import com.anjunar.scalaee.ui.statement.foreach
import com.anjunar.scalaee.ui.viewport.Viewport.viewport
import org.scalajs.dom

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.annotation.{JSExport, JSExportTopLevel}

// Scala EE UI Remote (16) in a browser: the program that shows a page (`remote-client`) and the page itself, both in the
// same document, with a connection in memory between them that a test can delay and cut (`remoteFixtures`,
// test/remote.spec.mjs). The page's first markup comes from Node.js, as from any server (`remoteServer`).

@reflect
final class Letter {
  val subject: Property[String] = Property("")
  val body: Property[String]    = Property("Dear Ada,\n")
  val kind: Property[String]    = Property("plain")
  val urgent: Property[Boolean] = Property(false)
}

trait RemotePages {
  @At("/")
  def desk: Page
  @At("/letters/:number")
  def letter(number: Int): Page
  @At("/choice")
  def choice: Page
}

object RemotePages extends PageContract[RemotePages] {
  val config: RouterConfig = RouterConfig(basePath = "/remote")
}

/** What the pages of all browsers share, as a database would be. */
final class RemoteWorld {
  val sent: mutable.ArrayBuffer[String] = mutable.ArrayBuffer.empty
  val keys: mutable.ArrayBuffer[String] = mutable.ArrayBuffer.empty
}

final class RemoteDocument(url: String, environment: UiEnvironment, world: RemoteWorld, boot: Boolean) extends Html {
  private given ExecutionContext = environment.executionContext

  val rows: ListProperty[String] = ListProperty("a", "b", "c")
  val count: Property[Int]       = Property(0)

  private def section(content: AbstractComponent ?=> Unit): ElementComponent = new ElementComponent {
    val tagName                  = "section"
    override def compose(): Unit = render(this)(content)
  }

  private def press(name: String)(handler: => Unit)(using AbstractComponent): Unit = {
    val _ = button(name) { id = name; buttonType("button"); onClick(_ => handler) }
  }

  private object Content extends RemotePages {
    def desk: Page = Future.successful(section {
      DocumentHead.requireCurrent.bind(HeadEntry.title("Desk"))
      heading(1) { text("Desk") {} }
      paragraph { id = "count"; text(count.map(_.toString)) {} }
      press("add")(count.set(count.get + 1))
      press("append")(rows.add(s"row ${rows.size}"))
      press("rotate")(rows.move(rows.size - 1, 0))
      press("drop")(rows.removeAt(0))
      ul { id = "rows"; foreach(rows)(row => li { input(s"of-$row", standalone = true) { AttributeDsl.setAttribute("title", row) }; text(row) {} }) }

      form(new Letter) { edited ?=>
        val subject = input(_.subject) { id = "subject" }
        paragraph { id = "echo"; text(subject.value.map(_.toUpperCase)) {} }
        textAreaInput(_.body) {
          id = "body"
          on("keydown", Keys("Enter").plain.prevent)(_ => world.keys += "body Enter")
          on("keydown", Keys("s").withShortcut.prevent)(_ => world.keys += "body Ctrl+s")
        }
        selectInput(_.kind, Seq(SelectOption("plain", Property("Plain")), SelectOption("sealed", Property("Sealed")))) { id = "kind" }
        checkboxInput(_.urgent) { id = "urgent" }
        button("Send") { id = "send"; buttonType("submit") }
        press("clear")(subject.value.set(""))
        press("focus")(subject.host.focus())
        on("submit") { _ =>
          val letter = edited.value.get
          world.sent += s"${letter.subject.get}|${letter.body.get}|${letter.kind.get}|${letter.urgent.get}"
          subject.value.set("")
        }
      }

      div {
        id = "keys"
        AttributeDsl.setAttribute("tabindex", "0")
        on("keydown") { event => world.keys += s"outer ${event.key}" }
        input("keyed", standalone = true) {
          id = "keyed"
          on("keydown") { event =>
            world.keys += s"inner ${event.key}${if (event.ctrl) " ctrl" else ""}"
            if (event.key == "x") event.stopPropagation()
          }
        }
      }
      div { id = "menu"; text("menu") {}; on("contextmenu", EventRule.prevent) { event => world.keys += s"menu ${event.button}" } }

      div {
        id = "area"
        on("pointermove") { event => world.keys += s"move ${event.x.toInt}" }
        on("pointerup") { event => world.keys += s"up ${event.x.toInt}" }
      }

      div { AttributeDsl.setAttribute("style", "height: 3000px") }
      routerLink(RemotePages(_.letter(1))) { id = "to-letter"; text("Letter 1") {} }
      routerLink(RemotePages(_.choice)) { id = "to-choice"; text("Choice") {} }
    })

    def letter(number: Int): Page = Future(section {
      DocumentHead.requireCurrent.bind(HeadEntry.title(s"Letter $number"))
      heading(1) { text(s"Letter $number") {} }
      routerLink(RemotePages(_.letter(number + 1))) { id = "next"; text("Next") {} }
      routerLink(RemotePages(_.desk)) { id = "to-desk"; text("Desk") {} }
      div { AttributeDsl.setAttribute("style", "height: 2000px") }
    })

    def choice: Page = Future.successful(section {
      heading(1) { text("Choice") {} }
      val people = comboBox[String]("person", standalone = true) {
        items = Seq("Ada", "Grace", "Barbara")
        converter = identity
        identityBy = identity
      }
      paragraph { id = "chosen"; text(people.value.map(chosen => if (chosen == null) "nobody" else chosen)) {} }
    })
  }

  private val router = new Router(RemotePages.routes(Content), url, RemotePages.config)
  private val top    = new DocumentHead

  override def compose(): Unit = {
    DocumentHead.provide(top)(using this)
    Router.provide(router)(using this)
    top.bind(HeadEntry.charset(), HeadEntry.title("Remote"))(using this)
    if (boot) top.bind(HeadEntry.script("boot", "/remote-boot.js", "type" -> "module"))(using this)
    render(this) {
      lang = "en"
      head {}
      body { viewport { DslLayer.child(router) {} } }
    }
  }
}

@JSExportTopLevel("remoteServer")
object RemoteServer {
  @JSExport
  def render(url: String): js.Promise[String] = {
    val environment        = UiServer.environment()
    given ExecutionContext = environment.executionContext
    UiServer.renderToStringAsync(environment)(new RemoteDocument(url, environment, new RemoteWorld, boot = true))
      .map("<!doctype html>" + _).toJSPromise
  }
}

@JSExportTopLevel("remoteFixtures")
object RemoteFixtures {
  private var world = new RemoteWorld
  private var pages = mutable.ArrayBuffer.empty[RemoteDocument]
  private val bench = new RemoteBench(visit => {
    val page = new RemoteDocument(visit.url, visit.environment, world, boot = true)
    pages += page
    page
  })

  /** Shows the page of this document, as the program of `RemoteClient.script` does over a WebSocket. */
  @JSExport def start(delay: Double): Unit = bench.start(dom.document, delay)
  @JSExport def delay(value: Double): Unit = bench.latency = value

  @JSExport def cut(reachable: Boolean): Unit = bench.cut(reachable)
  @JSExport def reach(): Unit                 = bench.reach()

  /** The server starts anew: it knows nothing of the pages it had. */
  @JSExport
  def restart(): Unit = {
    world = new RemoteWorld
    pages = mutable.ArrayBuffer.empty
    bench.restart()
  }

  /** Something happens on the server, to the page that was made last. */
  @JSExport def append(row: String): Unit = pages.last.rows.add(row)
  @JSExport def count(value: Int): Unit   = pages.last.count.set(value)
  @JSExport def counted(): Int            = pages.last.count.get
  @JSExport def pagesMade(): Int          = pages.size
  @JSExport def pagesAlive(): Int         = bench.pages
  @JSExport def sent(): js.Array[String]  = world.sent.toJSArray
  @JSExport def keys(): js.Array[String]  = world.keys.toJSArray

  @JSExport def told(from: Int): js.Array[String]  = bench.told.jsSlice(from)
  @JSExport def heard(from: Int): js.Array[String] = bench.heard.jsSlice(from)
}
