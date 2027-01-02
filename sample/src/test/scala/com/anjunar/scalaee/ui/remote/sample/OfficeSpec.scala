package com.anjunar.scalaee.ui.remote.sample

import com.anjunar.scalaee.ui.remote.testkit.{TestBrowser, TestFile, TestPage}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite

import scala.compiletime.uninitialized

/** The office as its users see it, on a server of its own (16.9, 16.10): what the test kit does, and what CDI and the session
  * do for a page.
  */
class OfficeSpec extends AnyFunSuite with BeforeAndAfterAll {
  private var server: Server = uninitialized

  override def beforeAll(): Unit = {
    sys.props("office.port") = "0"
    server = new Server
  }
  override def afterAll(): Unit = server.stop()

  private def signedIn(user: String): TestBrowser = {
    val browser = new TestBrowser(server.address)
    browser.post("/sign-in", "user" -> user)
    browser
  }

  private def visit(page: TestPage): Int = page.one("#who").text.split("visit ")(1).toInt

  test("who is not signed in gets no page") {
    val stranger = new TestBrowser(server.address)
    assert(stranger.get("/").body.contains("Sign in"))
    val error = intercept[AssertionError](stranger.open("/new"))
    assert(error.getMessage.contains("no RemoteClient.script"))
  }

  test("a form is checked and saved by the application's service, and the page goes on to the list") {
    val page = signedIn("ada").open("/new")
    assert(page.title == "New customer")
    page.button("Save").click()
    assert(page.text.contains("A customer has a name."))
    page.field("Name").enter("Joan")
    page.field("Mail").enter("nowhere")
    page.field("Mail").press("Enter")
    assert(page.text.contains("That is no mail address."))
    page.field("Mail").enter("joan@example.org")
    page.button("Save").click()
    page.await(page.title == "Customers")
    assert(page.address == "/")
    page.link("Joan").click()
    page.await(page.title == "Customer")
    assert(page.field("Mail").value == "joan@example.org")
    assert(server.bean[Customers].all.exists(_.name == "Joan"))
    page.back()
    page.await(page.title == "Customers")
    page.forward()
    page.await(page.title == "Customer")
    page.close()
  }

  test("what a program in the browser fills is a field of the form") {
    val page  = signedIn("ada").open("/new")
    val stars = page.one("office-stars")
    assert(page.all("script[type=module]").flatMap(_.attribute("src")) == Seq("/office-stars.js"))
    page.field("Name").enter("Lise")
    stars.enter("4")
    page.button("Save").click()
    page.await(page.title == "Customers")
    assert(page.one("#customers").text.contains("Lise ★★★★"))
    page.link("Lise").click()
    page.await(page.title == "Customer")
    assert(page.one("office-stars").value == "4")
    page.close()
  }

  test("a page is one request, from its first turn to its end, whatever becomes of its connection") {
    val browser = signedIn("ada")
    val first   = browser.get("/?a=b")
    assert(first.body.contains("ada at /, visit"))
    val page  = browser.open("/new")
    val begun = visit(page)
    val ended = OpenVisit.ended.get
    assert(page.one("#who").text == s"ada at /new, visit $begun")
    page.lose()
    page.comeBack()
    page.link("Customers").click()
    page.await(page.title == "Customers")
    assert(visit(page) == begun)
    assert(OpenVisit.ended.get == ended)
    page.close()
    waitUntil(OpenVisit.ended.get == ended + 1)
  }

  test("the pages of a browser share its session's beans, in the turn of a timer as well, and no other browser does") {
    val browser = signedIn("ada")
    val page    = browser.open("/")
    val beside  = browser.open("/")
    val another = signedIn("ada").open("/")
    page.one("[name=line]").enter("tea")
    page.button("Note").click()
    assert(page.one("#notepad").text == "tea")
    beside.one("[name=line]").enter("milk")
    beside.button("Note in a second").click()
    beside.await(beside.one("#notepad").text == "tea\nmilk")
    another.button("Note").click()
    assert(another.one("#notepad").text.isEmpty)
    Seq(page, beside, another).foreach(_.close())
  }

  test("a text that is longer than a message of the WebSocket may be comes whole") {
    val page = signedIn("ada").open("/")
    page.one("[name=line]").enter("ö" * 150_000)
    page.button("Note").click()
    assert(page.one("#notepad").text.length == 150_000)
    page.close()
  }

  test("signing out ends all pages of the browser, and nobody else's") {
    val browser = signedIn("ada")
    val page    = browser.open("/")
    val beside  = browser.open("/new")
    val away    = browser.open("/")
    val another = signedIn("grace").open("/")
    val ended   = OpenVisit.ended.get
    away.lose()
    page.button("Sign out").click()
    assert(page.isOver)
    beside.await(beside.isOver)
    away.comeBack()
    assert(away.isOver)
    waitUntil(OpenVisit.ended.get == ended + 3)
    assert(browser.get("/").body.contains("Sign in"))
    another.link("New customer").click()
    another.await(another.title == "New customer")
    another.close()
  }

  test("a page that is made again has what the user had entered") {
    val page   = signedIn("ada").open("/new")
    val before = visit(page)
    page.field("Name").enter("Mary")
    page.remake()
    assert(visit(page) != before)
    assert(page.field("Name").value == "Mary")
    page.button("Save").click()
    page.await(page.title == "Customers")
    assert(server.bean[Customers].all.exists(_.name == "Mary"))
    page.close()
  }

  test("a file goes from the page to its user, by the name that it has, and to nobody else") {
    val browser = signedIn("ada")
    val page    = browser.open("/")
    page.button("Export").click()
    val file = page.takeFiles().head
    assert(file.name == "customers.csv" && file.contentType.startsWith("text/csv"))
    assert(file.text.contains("Ada;ada@example.org\n"))
    assert(page.takeFiles().isEmpty)
    page.close()
  }

  test("a file of the user's comes to the page, unless it is too large or of another kind") {
    val page  = signedIn("ada").open("/")
    val field = page.one("input[type=file]")
    field.attach(TestFile("../more/new ones.csv", "text/csv", "Katherine;kj@example.org\nDorothy"))
    page.await(page.one("#customers").text.contains("Dorothy"))
    assert(server.bean[Customers].all.exists(known => known.name == "Katherine" && known.mail == "kj@example.org"))
    field.attach(TestFile("a picture.png", "image/png", "..."))
    page.await(page.one("#upload").text == "a picture.png is no CSV file.")
    field.attach(new TestFile("much.csv", "text/csv", new Array[Byte](200_000)))
    page.await(page.one("#upload").text == "much.csv is too large.")
    field.attach(TestFile("little.csv", "", "Mary Ann"))
    page.await(page.one("#customers").text.contains("Mary Ann"))
    assert(page.one("#upload").text.isEmpty)
    page.close()
  }

  test("a file's address answers its user alone, and no longer than the page lives") {
    val browser = signedIn("ada")
    val page    = browser.open("/")
    val address = page.one("input[type=file]").attribute("data-ui-upload").get
    def send(by: TestBrowser): Int = by.post(address).status
    assert(send(browser) == 400) // a form is no file
    assert(send(signedIn("ada")) == 404)
    page.link("New customer").click()
    page.await(page.title == "New customer")
    assert(send(browser) == 404)
    page.close()
  }

  test("what was entered and not saved is back after a reload and after a restart, and the user can drop it") {
    val page = signedIn("ada").open("/customers/1")
    page.field("Name").enter("Augusta")
    page.reload()
    assert(page.field("Name").value == "Augusta")
    assert(page.text.contains("What you entered and had not saved is back."))
    // Nobody has to be told where it never was away.
    page.remake()
    assert(page.field("Name").value == "Augusta")
    assert(!page.text.contains("is back"))
    page.reload()
    page.button("Discard").click()
    page.await(page.field("Name").value == "Ada")
    page.reload()
    assert(page.field("Name").value == "Ada" && !page.text.contains("is back"))
    page.close()
  }

  test("where somebody else has saved the record meanwhile, nothing is written over") {
    val customers = server.bean[Customers]
    customers.save(Customer(0, "Mary", "mary@example.org"))
    val id        = customers.all.find(_.name == "Mary").get.id
    val page      = signedIn("ada").open(s"/customers/$id")
    page.field("Name").enter("Marie")
    customers.save(Customer(id, "Maria", "maria@example.org"))
    page.remake()
    assert(page.field("Name").value == "Maria")
    assert(page.text.contains("This was changed in the meantime."))
    page.button("Use my entries").click()
    page.await(page.field("Name").value == "Marie")
    assert(page.field("Mail").value == "maria@example.org")
    page.button("Save").click()
    page.await(page.title == "Customers")
    assert(customers.find(id).contains(Customer(id, "Marie", "maria@example.org")))
    page.close()
  }

  test("the front page is everybody's, and waits for them") {
    val visitor = new TestBrowser(server.address)
    val answer  = visitor.get("/welcome")
    assert(answer.body.contains("Open from Monday") && answer.body.contains("data-wake=\"sign\""))
    assert(server.bean[Pages].front.size == 0)
    val page = visitor.open("/welcome")
    page.field("Your name").enter("Edith")
    page.button("Call me").click()
    assert(page.one("#answer").text == "We will call you, Edith.")
    assert(page.leaveAlone() && server.bean[Pages].front.size == 0)
    page.wake()
    assert(page.field("Your name").value == "Edith" && server.bean[Pages].front.size == 1)
    page.close()
    assert(visitor.get("/").body.contains("Sign in"))
  }

  test("a chart shows what somebody else sells, and a page that has ended hears of nothing") {
    val ada    = signedIn("ada").open("/sales")
    val grace  = signedIn("grace").open("/sales")
    val last   = ada.one(".ui-chart-slot[data-tip^=Q4]")
    val before = last.attribute("aria-label")
    assert(before.exists(_.matches("Q4: Sold \\d+, Planned 70")))
    grace.button("Sell one").click()
    ada.await(last.attribute("aria-label") != before)
    grace.await(grace.one(".ui-chart-slot[data-tip^=Q4]").attribute("aria-label") == last.attribute("aria-label"))
    // A picture that is there stays, and only its numbers are new.
    assert(last.isThere && ada.all(".ui-chart-plot rect").size == 4)
    Seq(ada, grace).foreach(_.close())
    server.bean[SalesBook].sell("Q4", 1)
  }

  test("a page that was parked has with its user what they had not saved, and how they had left it") {
    val page = signedIn("ada").open("/")
    page.button("Mail addresses").click()
    assert(page.leaveAlone())
    page.wake()
    page.await(page.one("#customers").text.contains("ada@example.org"))
    page.close()
  }

  test("a page is as the user has left it") {
    val page = signedIn("ada").open("/")
    page.button("Mail addresses").click()
    page.await(page.one("#customers").text.contains("ada@example.org"))
    page.reload()
    assert(page.one("#customers").text.contains("ada@example.org"))
    page.close()
  }

  private def waitUntil(isSo: => Boolean): Unit = {
    val until = System.nanoTime + 5_000_000_000L
    while (!isSo && System.nanoTime < until) Thread.sleep(10)
    assert(isSo)
  }
}
