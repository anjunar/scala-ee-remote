package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Property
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
import com.anjunar.scalaee.ui.html.{DocumentHead, ElementComponent, HeadEntry, Html}
import com.anjunar.scalaee.ui.html.AttributeDsl.{lang, lang_=}
import com.anjunar.scalaee.ui.html.Body.body
import com.anjunar.scalaee.ui.html.Button.{button, buttonType}
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.EventDsl.{on, onClick}
import com.anjunar.scalaee.ui.html.Head.head
import com.anjunar.scalaee.ui.html.Heading.heading
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.remote.testkit.Mirror
import com.anjunar.scalaee.ui.router.{At, Page, PageContract, RouteFailure, Router, RouterConfig}
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.viewport.Viewport.viewport
import org.scalatest.funsuite.AsyncFunSuite

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}

/** A whole document with a router, a head and forms, as a remote page (16.2, 16.5): the browser's own libraries, which know
  * nothing of it.
  */
class RemoteApplicationSpec extends AsyncFunSuite {
  import RemoteApplicationSpec.*
  import TestBrowser.until

  override implicit def executionContext: ExecutionContext = ExecutionContext.global

  private def ui(note: Note = new Note, saved: mutable.Buffer[String] = mutable.Buffer.empty): RemoteUi =
    new RemoteUi(visit => new Site(visit.url, visit.environment, note, saved))

  private def commands(browser: TestBrowser): Vector[Vector[Any]] = browser.mirror.commands.toVector

  private def title(browser: TestBrowser): String = browser.mirror.find("title").head.textContent

  private def until(browser: TestBrowser)(condition: => Boolean): Future[Unit] = TestBrowser.until { browser.read(); condition }

  test("a document has its head, its language and the page of its address") {
    val browser = new TestBrowser(ui(), "/notes/7")
    until(browser)(browser.trees > 0).map { _ =>
      assert(browser.mirror.find("html").head.attribute("lang") == "en")
      assert(title(browser) == "Note 7")
      assert(browser.mirror.find("h1").head.textContent == "Note 7")
      assert(commands(browser).isEmpty)
      assert(browser.mirror.find("a").head.rules("click").size == 1)
      assert(browser.mirror.find("a").head.attribute("href") == "/")
    }
  }

  test("a link leads to its page without a load, and Back and Forward as well") {
    val browser = new TestBrowser(ui(), "/")
    for {
      _ <- until(browser)(browser.trees > 0)
      _ = browser.click(browser.mirror.find("a").find(_.attribute("href") == "/notes/3").get)
      _ <- until(browser)(title(browser) == "Note 3")
      _ = assert(browser.mirror.find("h1").head.textContent == "Note 3")
      _ = assert(commands(browser).take(1) == Vector(Vector("u", "/notes/3")))
      _ <- until(browser)(commands(browser).exists(_.head == "y"))
      _ = browser.mirror.commands.clear()
      _ = browser.say(""""url":"/"""")
      _ <- until(browser)(browser.mirror.find("h1").head.textContent == "Notes")
      // The browser is there already: no address, and no scrolling, which it does itself.
      _ = assert(commands(browser).isEmpty)
      _ = browser.say(""""url":"/notes/3"""")
      _ <- until(browser)(title(browser) == "Note 3")
    } yield assert(browser.trees == 1)
  }

  test("a click with a key pressed is the browser's") {
    val browser = new TestBrowser(ui(), "/")
    for {
      _ <- until(browser)(browser.trees > 0)
      _ = browser.click(browser.mirror.find("a").find(_.attribute("href") == "/notes/3").get, ""","ctrl":1""")
      _ <- until(browser)(browser.done == 1)
    } yield assert(browser.mirror.find("h1").head.textContent == "Notes" && commands(browser).isEmpty)
  }

  test("an address without a page shows the page for it") {
    val browser = new TestBrowser(ui(), "/nowhere")
    until(browser)(browser.trees > 0 && browser.mirror.find("h1").nonEmpty)
      .map(_ => assert(browser.mirror.find("h1").head.textContent == "Not found"))
  }

  test("a form is bound to its model, checked, and sent") {
    val note    = new Note
    val saved   = mutable.Buffer.empty[String]
    val browser = new TestBrowser(ui(note, saved), "/notes/1")
    for {
      _ <- until(browser)(browser.trees > 0)
      form    = browser.mirror.find("form").head
      name    = browser.mirror.find("input").find(_.attribute("name") == "title").get
      tick    = browser.mirror.find("input").find(_.attribute("type") == "checkbox").get
      choice  = browser.mirror.find("select").head
      area    = browser.mirror.find("textarea").head
      _       = assert(form.rules("submit").nonEmpty)
      _       = assert(tick.properties("checked") == true)
      _       = assert(choice.properties("value") == "work")
      _       = assert(area.properties("value") == "first\nsecond")
      _       = browser.event(form, "submit")
      _       = browser.read()
      _       = assert(saved.isEmpty)
      _       = assert(browser.mirror.text.contains("A title, please"))
      _       = browser.enter(name, "Milk")
      _       = browser.enter(tick, false, "change")
      _       = browser.enter(choice, "home", "change")
      _       = browser.enter(area, "one\ntwo")
      _       = browser.event(form, "submit")
      _       = browser.read()
    } yield {
      assert(note.title.get == "Milk" && note.body.get == "one\ntwo" && note.kind.get == "home" && !note.done.get)
      assert(saved.toSeq == Seq("Milk"))
      assert(!browser.mirror.text.contains("A title, please"))
    }
  }

  test("a list to choose from opens over the page, and closes with the choice") {
    val browser = new TestBrowser(ui(), "/choice")
    def has(name: String): Boolean = browser.mirror.root.descendants.exists(_.attribute("class").split(' ').contains(name))
    for {
      _ <- until(browser)(browser.trees > 0)
      box = browser.mirror.root.descendants.find(_.attribute("role") == "combobox").get
      _   = assert(box.attribute("aria-expanded") == "false")
      _   = browser.click(box)
      _ <- until(browser)(box.attribute("aria-expanded") == "true")
      _ = assert(has("ui-combo-box__dropdown"), Mirror.show(browser.mirror.root))
      _ = browser.event(box, "keydown", ""","key":"Escape"""")
      _ <- until(browser)(box.attribute("aria-expanded") == "false")
    } yield assert(!has("ui-combo-box__dropdown"))
  }
}

object RemoteApplicationSpec {

  trait Pages {
    @At("/")
    def notes: Page
    @At("/notes/:id")
    def note(id: Int): Page
    @At("/choice")
    def choice: Page
    @At("/not-found", status = 404)
    def notFound: Page
  }
  object Pages extends PageContract[Pages] {
    val config: RouterConfig = RouterConfig(
      renderErrorsOnServer = true,
      onFailure = {
        case RouteFailure.NotMatched(_) => Some(Pages(_.notFound).path)
        case _                          => None
      }
    )
  }

  private def section(content: AbstractComponent ?=> Unit): ElementComponent = new ElementComponent {
    val tagName                  = "section"
    override def compose(): Unit = render(this)(content)
  }

  final class Site(url: String, environment: UiEnvironment, note: Note, saved: mutable.Buffer[String]) extends Html {
    private given ExecutionContext = environment.executionContext

    private object Content extends Pages {
      def notes: Page = Future.successful(section {
        heading(1) { text("Notes") {} }
        (1 to 3).foreach(id => routerLink(Pages(_.note(id))) { text(s"note $id") {} })
      })

      def note(id: Int): Page = Future {
        section {
          DocumentHead.requireCurrent.bind(HeadEntry.title(s"Note $id"))
          heading(1) { text(s"Note $id") {} }
          editor()
        }
      }

      def choice: Page = Future.successful(section {
        comboBox[String]("owner", standalone = true) {
          items = Seq("Ada", "Grace")
          converter = identity
          identityBy = identity
        }
      })

      def notFound: Page = Future.successful(section(heading(1) { text("Not found") {} }))
    }

    private def editor()(using AbstractComponent): Unit = {
      val _ = form(Site.this.note) { edited ?=>
        val title = input(_.title) {}
        div { text(title.messages.map(_.mkString(" "))) {} }
        textAreaInput(_.body) {}
        selectInput(_.kind, Seq(SelectOption("work", Property("Work")), SelectOption("home", Property("Home")))) {}
        checkboxInput(_.done) {}
        button("Save") { buttonType("submit") }
        on("submit") { _ => if (edited.validate()) saved += Site.this.note.title.get }
      }
    }

    private val router = new Router(Pages.routes(Content), url, Pages.config)
    private val top    = new DocumentHead

    override def compose(): Unit = {
      DocumentHead.provide(top)(using this)
      Router.provide(router)(using this)
      top.bind(HeadEntry.charset(), HeadEntry.title("Notes"))(using this)
      render(this) {
        lang = "en"
        head {}
        body {
          routerLink(Pages(_.notes)) { text("All") {} }
          viewport { DslLayer.child(router) {} }
        }
      }
    }
  }
}
