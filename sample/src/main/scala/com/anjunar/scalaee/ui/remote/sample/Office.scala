package com.anjunar.scalaee.ui.remote.sample

import com.anjunar.scalaee.property.ListProperty
import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpSession}
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.cdi.inject
import com.anjunar.scalaee.ui.chart.CartesianChart.*
import com.anjunar.scalaee.ui.chart.ChartAxis.*
import com.anjunar.scalaee.ui.chart.ChartSeries.*
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}
import com.anjunar.scalaee.ui.control.data.ListDataSource
import com.anjunar.scalaee.ui.control.table.TableColumn.{cell, column}
import com.anjunar.scalaee.ui.control.table.TableView.{onRowDoubleClick, tableView}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.dsl.DslLayer.render
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.InputContainer.inputContainer
import com.anjunar.scalaee.ui.forms.IslandInput.islandInput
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
import com.anjunar.scalaee.ui.memory.remembered
import com.anjunar.scalaee.ui.remote.FileUpload.{accept, fileUpload, maxSize}
import com.anjunar.scalaee.ui.remote.{RemoteClient, RemoteFiles, UploadProblem}
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.router.{At, Page, PageContract, Router}
import com.anjunar.scalaee.ui.statement.{foreach, when}
import com.anjunar.scalaee.ui.viewport.Viewport
import com.anjunar.scalaee.ui.viewport.Viewport.viewport

import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.DurationInt
import scala.concurrent.{ExecutionContext, Future}

trait OfficePages {
  @At("/")
  def customers: Page
  @At("/new")
  def newCustomer: Page
  @At("/table")
  def table: Page
  @At("/sales")
  def sales: Page
  @At("/customers/:id")
  def customer(id: Int): Page
}

object OfficePages extends PageContract[OfficePages]

/** An office for who is signed in: its customers, a form for one of them, and a notepad that all pages of a browser share.
  * The server renders it for the first answer, and it is the page that lives. Nothing of it is the browser's.
  */
final class Office(url: String, environment: UiEnvironment) extends Html {
  private given ExecutionContext = environment.executionContext

  private val router = new Router(OfficePages.routes(Content), url)
  private val top    = new DocumentHead

  override def compose(): Unit = {
    DocumentHead.provide(top)(using this)
    Router.provide(router)(using this)
    top.bind(HeadEntry.charset(), RemoteClient.script(s"/${RemoteClient.fileName}", socket = "/ui"), Office.styles)(using this)
    render(this) {
      lang = "en"
      head {}
      body {
        val request = inject[HttpServletRequest]
        paragraph { id = "who"; text(s"${request.remoteUser.getOrElse("nobody")} at ${request.requestURI}, visit ${inject[Visit].number}") {} }
        routerLink(OfficePages(_.customers)) { text("Customers") {} }
        routerLink(OfficePages(_.table)) { text("Table") {} }
        routerLink(OfficePages(_.sales)) { text("Sales") {} }
        routerLink(OfficePages(_.newCustomer)) { text("New customer") {} }
        press("Sign out")(inject[HttpSession].invalidate())
        DslLayer.child(router) {}
        notepad()
      }
    }
  }

  private def press(name: String)(handler: => Unit)(using AbstractComponent): Unit = {
    val _ = button(name) { buttonType("button"); onClick(_ => handler) }
  }

  private def section(title: String)(content: AbstractComponent ?=> Unit): Page = Future.successful(new ElementComponent {
    val tagName                  = "section"
    override def compose(): Unit = render(this) {
      DocumentHead.requireCurrent.bind(HeadEntry.title(title))
      heading(1) { text(title) {} }
      content
    }
  })

  private object Content extends OfficePages {
    def customers: Page = section("Customers") {
      val customers = inject[Customers]
      val shown     = ListProperty(customers.all*)
      // It is as the user has left it after a reload as well.
      val showsMail = remembered("customers.mail", false)
      ul {
        id = "customers"
        foreach(shown) { known =>
          li {
            routerLink(OfficePages(_.customer(known.id))) { text(known.name) {} }
            text(" " + "★" * known.stars.toIntOption.getOrElse(0)) {}
            when(showsMail) { text(s" ${known.mail}") {} }
          }
        }
      }
      press("Mail addresses")(showsMail.set(!showsMail.get))
      // Files go by HTTP. What is written is written in the browser's request for it, and not in the page.
      press("Export") {
        val all = customers.all
        RemoteFiles.download("customers.csv", "text/csv; charset=utf-8")(out => all.foreach(known => out.write(s"${known.name};${known.mail}\n".getBytes(UTF_8))))
      }
      val upload = fileUpload { file =>
        new String(file.bytes, UTF_8).linesIterator.map(_.split(';')).filter(_.head.nonEmpty)
          .foreach(line => customers.save(Customer(0, line.head, line.lift(1).getOrElse(""))))
        shown.setAll(customers.all)
      } {
        accept(".csv", "text/csv")
        maxSize(100_000)
      }
      paragraph {
        id = "upload"
        text(upload.problem.map {
          case Some(UploadProblem.TooLarge(name, _))  => s"$name is too large."
          case Some(UploadProblem.NotAccepted(name)) => s"$name is no CSV file."
          case Some(UploadProblem.Interrupted(name)) => s"$name has not come."
          case None                                  => ""
        }) {}
      }
    }

    // The columns are dragged by their edges and headers, and a customer opens in a window of the page.
    def table: Page = section("Table") {
      val customers = inject[Customers]
      val shown     = ListProperty(customers.all*)
      viewport {
        AttributeDsl.setAttribute("style", "position: relative; height: 480px")
        div {
          AttributeDsl.setAttribute("style", "display: flex; height: 100%")
          tableView(ListDataSource.of(shown)) {
            column[Customer, String]("Name")(cell((known: Customer) => text(known.name) {}))
            column[Customer, String]("Mail")(cell((known: Customer) => text(known.mail) {}))
            column[Customer, String]("Stars")(cell((known: Customer) => text("★" * known.stars.toIntOption.getOrElse(0)) {}))
            onRowDoubleClick[Customer] { known =>
              lazy val window: Viewport.WindowConf = Viewport.addWindow(known.name, 360, 300, resizable = true) {
                edit(known) { shown.setAll(customers.all); Viewport.closeWindow(window) }
              }
              val _ = window
            }
          }
        }
      }
    }

    // Every page that is open shows what anybody sells, as soon as it is sold.
    def sales: Page = section("Sales") {
      val book  = inject[SalesBook]
      val shown = ListProperty(book.all*)
      AbstractComponent.own(book.onSale(() => environment.dispatcher.execute(() => shown.setAll(book.all))))
      cartesianChart(shown) {
        caption = "Sold and planned by quarter"
        xAxis(_.quarter) {}
        barSeries("Sold", _.sold) {}
        lineSeries("Planned", _.planned) {}
      }
      press("Sell one")(book.sell("Q4", 1))
    }

    def newCustomer: Page = section("New customer")(edit(Customer(0, "", ""))(Router.navigate(OfficePages(_.customers))))

    def customer(id: Int): Page = section("Customer") {
      inject[Customers].find(id) match {
        case Some(known) => edit(known)(Router.navigate(OfficePages(_.customers)))
        case None        => paragraph { text("There is no such customer.") {} }
      }
    }
  }

  private def edit(customer: Customer)(saved: => Unit)(using AbstractComponent): Unit = {
    val model = new CustomerForm
    model.name.set(customer.name)
    model.mail.set(customer.mail)
    model.stars.set(customer.stars)
    val _ = form(model) { edited ?=>
      inputContainer("Name") { input(_.name) {} }
      inputContainer("Mail") { input(_.mail) {} }
      // Filled by a program in the browser: for the page a field like the others.
      islandInput("office-stars", HeadEntry.module(Office.StarsAddress))(_.stars) {}
      button("Save") { buttonType("submit") }
      on("submit", EventRule.prevent) { _ =>
        if (edited.validate()) {
          inject[Customers].save(Customer(customer.id, model.name.get.trim, model.mail.get.trim, model.stars.get))
          saved
        }
      }
    }
  }

  /** What the pages of a browser share is the session's, and each reads it for itself. */
  private def notepad()(using AbstractComponent): Unit = {
    val lines = ListProperty(inject[Notepad].lines*)
    val line  = input("line", standalone = true) {}

    def note(): Unit = {
      inject[Notepad].add(line.value.get)
      line.value.set("")
      lines.setAll(inject[Notepad].lines)
    }
    press("Note")(note())
    // A timer's turn is the page's as well.
    press("Note in a second") { val _ = environment.dispatcher.schedule(1.second)(note()) }
    ul { id = "notepad"; foreach(lines)(line => li(text(line) {})) }
  }
}

object Office {

  /** Where the server has the program of the island `office-stars`. */
  val StarsAddress: String = "/office-stars.js"

  /** What a window needs to be seen as one, and to be taken by its edges. */
  private val styles = HeadEntry("office-styles", "style", Nil, Some(
    """.ui-window { box-sizing: border-box; border: 1px solid; background: white; box-shadow: 0 4px 16px #0004 }
      |.ui-window__header { display: flex; justify-content: space-between; background: #eee; cursor: move }
      |.ui-window__handle { position: absolute; width: 10px; height: 10px }
      |.ui-window__handle--n, .ui-window__handle--s { inset-inline: 10px; width: auto; cursor: ns-resize }
      |.ui-window__handle--e, .ui-window__handle--w { inset-block: 10px; height: auto; cursor: ew-resize }
      |.ui-window__handle--ne, .ui-window__handle--sw { cursor: nesw-resize }
      |.ui-window__handle--nw, .ui-window__handle--se { cursor: nwse-resize }
      |.ui-window__handle--n, .ui-window__handle--ne, .ui-window__handle--nw { top: -5px }
      |.ui-window__handle--s, .ui-window__handle--se, .ui-window__handle--sw { bottom: -5px }
      |.ui-window__handle--e, .ui-window__handle--ne, .ui-window__handle--se { right: -5px }
      |.ui-window__handle--w, .ui-window__handle--nw, .ui-window__handle--sw { left: -5px }
      |.ui-table-header-cell { box-sizing: border-box; position: relative }
      |""".stripMargin), rawText = true)
}
