package com.anjunar.scalaee.ui.browsertests

import com.anjunar.scalaee.property.{ListProperty, Property, Subscription}
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.ui.browser.{EventRule, IslandElement, Keys}
import com.anjunar.scalaee.ui.chart.CartesianChart.*
import com.anjunar.scalaee.ui.chart.ChartAxis.*
import com.anjunar.scalaee.ui.chart.ChartSeries.*
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.dsl.DslLayer.render
import com.anjunar.scalaee.ui.forms.CheckboxInput.checkboxInput
import com.anjunar.scalaee.ui.forms.ComboBox.*
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.IslandInput
import com.anjunar.scalaee.ui.forms.IslandInput.islandInput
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
import com.anjunar.scalaee.ui.html.Island
import com.anjunar.scalaee.ui.html.Island.give
import com.anjunar.scalaee.ui.html.Li.li
import com.anjunar.scalaee.ui.html.Paragraph.paragraph
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.Ul.ul
import com.anjunar.scalaee.ui.html.{AttributeDsl, DocumentHead, ElementComponent, HeadEntry, Html}
import com.anjunar.scalaee.ui.remote.RemoteUi
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.router.{At, Page, PageContract, Router, RouterConfig}
import com.anjunar.scalaee.ui.ssr.UiServer
import com.anjunar.scalaee.ui.statement.{foreach, when}
import com.anjunar.scalaee.ui.viewport.Viewport.viewport
import org.scalajs.dom

import scala.collection.mutable
import scala.concurrent.duration.DurationInt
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
  @At("/island")
  def island: Page
  @At("/shelf")
  def shelf: Page
  @At("/folds")
  def folds: Page
  @At("/chart")
  def chart: Page
}

object RemotePages extends PageContract[RemotePages] {
  val config: RouterConfig = RouterConfig(basePath = "/remote")
}

final case class Sale(month: String, revenue: Double, plan: Double)

/** What the pages of all browsers share, as a database would be. */
final class RemoteWorld {
  val sent: mutable.ArrayBuffer[String] = mutable.ArrayBuffer.empty
  val keys: mutable.ArrayBuffer[String] = mutable.ArrayBuffer.empty
  var shelf: Seq[String]                = Seq("ink", "paper", "wax")
  var draft: String                     = "Hello"
}

final class RemoteDocument(url: String, environment: UiEnvironment, world: RemoteWorld, boot: Boolean) extends Html {
  private given ExecutionContext = environment.executionContext

  val rows: ListProperty[String] = ListProperty("a", "b", "c")
  val count: Property[Int]       = Property(0)
  var note: IslandInput          = null
  val sales: ListProperty[Sale]  = ListProperty(Seq("Jan", "Feb", "Mar", "Apr").zipWithIndex.map((month, at) => Sale(month, 80 + at * 20, 90 + at * 15))*)
  val showsPlan: Property[Boolean] = Property(true)

  private final class Tag(val tagName: String, content: Tag ?=> Unit) extends ElementComponent {
    override def compose(): Unit = render(this)(content(using this))
  }
  private def section(content: AbstractComponent ?=> Unit): ElementComponent                   = new Tag("section", content)
  private def tag(name: String, id: String)(content: Tag ?=> Unit)(using AbstractComponent): Unit = {
    val _ = DslLayer.child(new Tag(name, content)) { AttributeDsl.id = id }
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
        press("template")(subject.value.set("From a template"))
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

    def island: Page = Future.successful(section {
      val shows = Property(true)
      val tone  = Property("calm")
      when(shows) {
        note = islandInput("test-note", "note", standalone = true) {
          id = "note"
          give("tone", tone)
          on("shouted")(event => world.keys += s"shouted ${event.detail}")
          on("keydown", Keys("Escape").plain)(_ => world.keys += "closed")
          on("wandered", EventRule.any.throttle(200.millis))(event => world.keys += s"at ${event.detail}")
        }
        note.value.set(world.draft)
        note.own(note.focusedProperty.onChange((_, now) => world.keys += (if (now) "in" else "out")))
      }
      paragraph { id = "tone"; text(tone) {} }
      press("merry")(tone.set("merry"))
      press("toggle")(shows.set(!shows.get))
      press("ask")(note.host.focus())
      press("fix")(note.editableProperty.set(!note.editableProperty.get))
      press("save") {
        world.sent += note.value.get
        note.dirtyProperty.set(false)
      }
      div { AttributeDsl.setAttribute("id", "around"); on("keydown")(event => world.keys += s"around ${event.key}"); input("beside", standalone = true) { id = "beside" } }
    })

    def shelf: Page = Shelf()

    // What the browser opens itself and what the page does, and islands that the page listens to and does not.
    def folds: Page = Future.successful(section {
      tag("details", "own") { tag("summary", "own-title")(text("The browser's") {}); paragraph { text("What it hides") {} } }
      val isOpen = Property(false)
      tag("details", "led") {
        val led = summon[AbstractComponent]
        val _   = led.own(isOpen.observe(open => if (open) AttributeDsl.setAttribute("open", "") else AttributeDsl.removeAttribute("open")))
        tag("summary", "led-title") {
          text("The page's") {}
          on("click", EventRule.prevent) { _ => world.sent += "led"; isOpen.set(!isOpen.get) }
        }
        when(isOpen)(paragraph { text("What the page has for it") {} })
      }
      Island.island("quiet-box") { id = "quiet" }
      div {
        onClick(_ => world.sent += "around")
        Island.island("quiet-box") { id = "amid" }
      }
      Island.island("heard-box") { id = "heard"; on("told")(_ => world.sent += "told") }
      press("beside")(world.sent += "beside")
    })

    def chart: Page = Future.successful(section {
      cartesianChart(sales) {
        caption = "Revenue and plan by month"
        xAxis(_.month) {}
        barSeries("Revenue", _.revenue) {}
        lineSeries("Plan", _.plan) { seriesVisible = showsPlan }
        onPick(slot => world.sent += s"picked ${slot.item.month}")
      }
    })
  }

  private object Shelf {
    def apply(): Page = Future.successful(section {
      heading(1) { text("Shelf") {} }
      ul {
        id = "shelf"
        foreach(ListProperty(world.shelf*)) { thing =>
          li {
            text(thing) {}
            button("Take") { buttonType("button"); onClick(_ => world.sent += s"take $thing") }
          }
        }
      }
      form(new Letter) { edited ?=>
        input(_.subject) { id = "subject" }
        selectInput(_.kind, Seq(SelectOption("plain", Property("Plain")), SelectOption("sealed", Property("Sealed")))) { id = "kind" }
        button("Order") { id = "order"; buttonType("submit") }
        on("submit") { _ => world.sent += s"order ${edited.value.get.subject.get}|${edited.value.get.kind.get}" }
      }
      press("play") { val _ = RemoteUi.keepOpen() }
      paragraph { id = "words"; text("Nothing to do here.") {} }
      div { AttributeDsl.setAttribute("style", "height: 3000px") }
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
  @JSExport def start(delay: Double, wake: js.UndefOr[String]): Unit = bench.start(dom.document, delay, wake.orNull)
  @JSExport def delay(value: Double): Unit = bench.latency = value

  @JSExport def cut(reachable: Boolean): Unit = bench.cut(reachable)
  @JSExport def reach(): Unit                 = bench.reach()
  @JSExport def shut(): Unit                  = bench.shut()
  @JSExport def end(code: Int): Unit          = bench.end(code)

  /** What a new note begins with. */
  @JSExport def draft(text: String): Unit = world.draft = text

  /** What is on the shelf by now. */
  @JSExport def stock(things: js.Array[String]): Unit = world.shelf = things.toSeq

  /** The server starts anew: it knows nothing of the pages it had. */
  @JSExport
  def restart(): Unit = {
    world = new RemoteWorld
    pages = mutable.ArrayBuffer.empty
    bench.restart()
  }

  private var written = 0
  private var filled  = 0

  /** The program of `test-note`: a text to edit, and a field that is nobody's business. */
  @JSExport def defineNote(): Unit = IslandElement.define("test-note") { island =>
    filled += 1
    val editor = dom.document.createElement("div").asInstanceOf[dom.HTMLElement]
    val inner  = dom.document.createElement("input").asInstanceOf[dom.HTMLInputElement]
    val mood   = dom.document.createElement("i").asInstanceOf[dom.HTMLElement]
    editor.setAttribute("contenteditable", "true")
    inner.name = "subject"
    Seq(editor, inner, mood).foreach(island.element.appendChild)
    editor.addEventListener("input", (_: dom.Event) => island.changed())
    editor.addEventListener("keydown", (event: dom.KeyboardEvent) => {
      if (event.key == "F4") island.tell("shouted", editor.textContent.toUpperCase)
      // It has a menu open, as it were.
      if (event.key == "Escape" && editor.textContent.endsWith("...")) event.stopPropagation()
    })
    editor.addEventListener("pointermove", (event: dom.PointerEvent) => island.tell("wandered", event.clientX.toInt.toString))
    island.field { () => written += 1; editor.textContent }(text => editor.textContent = text)
    island.own(island.property("tone", "none").observe(tone => mood.textContent = tone))
    island.own(island.property("readOnly", false).observe(fixed => editor.setAttribute("contenteditable", (!fixed).toString)))
    island.onFocus(editor.focus())
    island.own(Subscription.onClose { island.element.textContent = "" })
  }

  /** How often a note has written down what it holds, and how many have been filled. */
  @JSExport def writes(): Int     = written
  @JSExport def notes(): Int      = filled
  @JSExport def note(): String    = pages.last.note.value.get
  @JSExport def isDirty(): Boolean = pages.last.note.dirtyProperty.get

  /** Something happens on the server, to the page that was made last. */
  @JSExport def append(row: String): Unit = pages.last.rows.add(row)
  @JSExport def count(value: Int): Unit   = pages.last.count.set(value)
  @JSExport def counted(): Int            = pages.last.count.get
  @JSExport def pagesMade(): Int          = pages.size
  @JSExport def pagesAlive(): Int         = bench.pages
  @JSExport def sent(): js.Array[String]  = world.sent.toJSArray
  @JSExport def keys(): js.Array[String]  = world.keys.toJSArray

  /** The chart's rows, on the server. */
  @JSExport def sell(index: Int, revenue: Double): Unit = {
    val sales = pages.last.sales
    sales.update(index, sales(index).copy(revenue = revenue))
  }
  @JSExport def addMonth(month: String, revenue: Double, plan: Double): Unit = pages.last.sales.add(Sale(month, revenue, plan))
  @JSExport def showPlan(shown: Boolean): Unit                               = pages.last.showsPlan.set(shown)

  @JSExport def told(from: Int): js.Array[String]  = bench.told.jsSlice(from)
  @JSExport def heard(from: Int): js.Array[String] = bench.heard.jsSlice(from)
}
