package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.cdi.context.{ApplicationScoped, RequestScoped, SessionScoped}
import com.anjunar.scalaee.cdi.inject.{Instance, Produces, Singleton}
import com.anjunar.scalaee.annotation.PreDestroy
import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.remote.PageRequest
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.rs.{GET, Path, Produces as ProducesType}
import com.anjunar.scalaee.rs.client.{ClientBuilder, DeferredCalls}
import com.anjunar.scalaee.rs.json.mapper.JsonMapperFeature
import com.anjunar.scalaee.servlet.cdi.ServerStartup
import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpSession}
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.cdi.inject
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.component.AbstractComponent.own
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.forms.Form
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.InputContainer.inputContainer
import com.anjunar.scalaee.ui.html.{Anchor, DocumentHead, HeadEntry}
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.rest.{Calls, RenderRequest, RenderRequestFilter}
import com.anjunar.scalaee.ui.router.{Route, Router, RouterConfig}
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.statement.foreach
import com.anjunar.scalaee.validation.constraints.*

import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** An application as one is written with Remote: signed-in users, a list, a form, and its services from CDI
  * (docs/ARCHITECTURE.md 7.4). Nothing of it runs in the browser.
  */
final class Shop(page: PageRequest) {
  import Shop.*

  def main: Tag = new Tag("main")({
    val router = new Router(routes, page.address, RouterConfig(basePath = Home))(using summon[Tag].environment.executionContext)
    Router.provide(router)
    val request = inject[HttpServletRequest]
    val visit   = inject[Visit]
    val browser = inject[Browser]
    browser.opened()
    tag("p", "who") { text(s"${request.remoteUser.getOrElse("nobody")} ${request.locale} ${request.requestURI}") {} }
    tag("p", "visit") { text(s"${visit.number}") {} }
    tag("p", "clicks") { text(visit.clicks.map(_.toString)) {} }
    tag("p", "pages") { text(s"${browser.pages}") {} }
    val told = Property("")
    tag("p", "told") { text(told) {} }
    tag("nav") {
      link("all", "/")
      link("new", "/new")
      tag("button", "click", "type" -> "button") { on("click")(_ => inject[Visit].click()); text("click") {} }
      // A timer's turn is the page's as well.
      tag("button", "later", "type" -> "button") {
        on("click") { _ =>
          val _ = own(summon[AbstractComponent].environment.dispatcher.schedule(50.millis)(told.set(s"later ${inject[Visit].number} ${inject[Browser].pages}")))
        }
        text("later") {}
      }
      tag("button", "ask", "type" -> "button") {
        on("click")(_ => Calls.callTry(inject[DeferredCalls[WhoApi]])(_.who())(answer => told.set(s"asked ${answer.fold(_.toString, identity)} ${inject[Visit].number}")))
        text("ask") {}
      }
      tag("button", "sign-out", "type" -> "button") { on("click")(_ => inject[HttpSession].invalidate()); text("Sign out") {} }
    }
    tag("section") { DslLayer.child(router) {} }
  })

  private def link(id: String, to: String)(using AbstractComponent): Unit = {
    val _ = routerLink(to) { summon[Anchor].setAttribute("id", id); text(id) {} }
  }

  private def show(title: String)(content: AbstractComponent ?=> Unit): Future[AbstractComponent] = Future.successful(Route.component {
    DocumentHead.requireCurrent.bind(HeadEntry.title(title))
    tag("h1") { text(title) {} }
    content
  })

  private val routes = Seq(
    Route.view("/")(_ => show("Customers") {
      val customers = ListProperty[Customer]()
      inject[Customers].all.foreach(customers.add)
      tag("ul", "customers") {
        foreach(customers)(customer => tag("li") { val _ = routerLink(s"/edit/${customer.id}") { text(customer.name) {} } })
      }
    }),
    Route.view("/new")(_ => show("New customer")(edit(None))),
    Route.view("/edit/:id")(context => {
      val known = context.pathParams("id").toIntOption
      show("Customer")(known.flatMap(inject[Customers].find) match {
        case None           => tag("p", "missing") { text("There is no such customer.") {} }
        case Some(customer) => edit(Some(customer))
      })
    })
  )

  private def edit(customer: Option[Customer])(using AbstractComponent): Unit = {
    val model = new CustomerForm
    customer.foreach { known => model.name.set(known.name); model.mail.set(known.mail) }
    val _ = form(model) {
      val editor = summon[Form[CustomerForm]]
      on("submit", EventRule.prevent) { _ =>
        if (editor.validate()) {
          inject[Customers].save(Customer(customer.fold(0)(_.id), model.name.get.trim, model.mail.get.trim))
          Router.back("/")
        }
      }
      inputContainer("Name") { val _ = input("name") { summon[Input].setAttribute("id", "name") } }
      inputContainer("Mail") { val _ = input("mail") { summon[Input].setAttribute("id", "mail") } }
      tag("button", "save") { text("Save") {} }
    }
  }
}

object Shop {
  final val Home = "/shop"

  def of(container: Instance[Any])(page: PageRequest): AbstractComponent = {
    // Calls to the server itself go to the address that it knows, not to one that the browser names.
    container.select[RenderRequest].get.begin(s"http://${page.http.localAddr}:${page.http.localPort}", page.headers)
    new Shop(page).main
  }

  /** The visits that have ended, for the tests. */
  val ended = new AtomicInteger
}

final case class Customer(id: Int, name: String, mail: String)

final class CustomerForm {
  @NotBlank(message = "A customer has a name.") @Size(max = 40) val name: Property[String] = Property("")
  @Email(message = "That is no mail address.") val mail: Property[String]                  = Property("")
}

/** The service of the application, and in a real one the transactions of its database. */
trait Customers {
  def all: Seq[Customer]
  def find(id: Int): Option[Customer]
  def save(customer: Customer): Unit
}

@ApplicationScoped class StoredCustomers extends Customers {
  private val stored = new ConcurrentSkipListMap[Int, Customer]
  save(Customer(0, "Ada", "ada@example.org"))

  def all: Seq[Customer]              = stored.values.asScala.toSeq
  def find(id: Int): Option[Customer] = Option(stored.get(id))
  def save(customer: Customer): Unit  = synchronized {
    val id = if (customer.id != 0) customer.id else if (stored.isEmpty) 1 else stored.lastKey + 1
    val _  = stored.put(id, customer.copy(id = id))
  }
}

/** One for each page, however long that is open. */
trait Visit {
  def number: Int
  def clicks: Property[Int]
  def click(): Unit
}

@RequestScoped class OneVisit extends Visit {
  private val own           = OneVisit.numbers.incrementAndGet()
  private val count         = Property(0)
  def number: Int           = own
  def clicks: Property[Int] = count
  def click(): Unit         = count.set(count.get + 1)
  @PreDestroy def end(): Unit = { val _ = Shop.ended.incrementAndGet() }
}

object OneVisit {
  val numbers = new AtomicInteger
}

/** One for each browser that is signed in. */
trait Browser {
  def opened(): Unit
  def pages: Int
}

@SessionScoped class OneBrowser extends Browser {
  private val count  = new AtomicInteger
  def opened(): Unit = { val _ = count.incrementAndGet() }
  def pages: Int     = count.get
}

/** An API of the server's, which a page calls through its contract with the user's own cookie. */
@Path("/who") trait WhoApi {
  @GET @ProducesType("text/plain") def who(): String
}

@Singleton object ShopBeans {
  /** The tests start their own server. */
  @Produces @Singleton def startup: ServerStartup = ServerStartup.Disabled

  @Produces @Singleton def who(request: RenderRequest): DeferredCalls[WhoApi] =
    ClientBuilder.newBuilder.register(JsonMapperFeature(JsonMapper.permitAll)).register(RenderRequestFilter(request)).build().target("").calls[WhoApi]
}
