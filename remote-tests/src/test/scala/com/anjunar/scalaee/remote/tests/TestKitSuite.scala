package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.remote.cdi.RemoteCdi
import com.anjunar.scalaee.remote.ember.EmberInput
import com.anjunar.scalaee.remote.testkit.{RemoteTestKit, TestFile, TestPage, TestSite}
import com.anjunar.scalaee.remote.{Remote, RemoteSettings}
import com.anjunar.scalaee.servlet.cdi.ServletCdi
import com.anjunar.scalaee.servlet.container.Servlets
import com.anjunar.scalaee.servlet.http.{HttpFilter, HttpServlet, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.servlet.{Authentication, DispatcherType, FilterChain}
import munit.FunSuite

import java.util.UUID

/** Pages in a test without a browser and without a network (docs/ARCHITECTURE.md 8). */
class TestKitSuite extends FunSuite {

  private def visiting(settings: RemoteSettings => RemoteSettings = identity, address: String = "/")(test: TestPage => Unit): Unit = {
    val page = RemoteTestKit.open(settings(RemoteSettings().setAnonymous(true).setFormMapper(TestForms.mapper)), address)(TestPages.of)
    try test(page)
    finally page.close()
  }

  test("a page is used as its user does it") {
    visiting() { page =>
      page.button("add").click()
      page.button("add").click()
      assertEquals(page.one("#count").text, "2")
      page.one("#name").enter("Ada")
      assertEquals(page.one("#greeting").text, "Hello Ada")
      page.button("send").click()
      assertEquals(page.one("#log").text, "sent")
      page.button("sleepy").click()
      assertEquals(page.one("#log").text, "sent, sleepy")
      page.button("many").click()
      assertEquals(page.all("#rows li").size, 2000)
    }
  }

  test("a page that changes without its user is waited for") {
    visiting(address = "/ticking") { page =>
      page.await(page.one("#count").text.toInt >= 3)
    }
  }

  test("what fails in the page fails the test") {
    visiting() { page =>
      val error = intercept[AssertionError](page.button("fail").click())
      assertEquals(error.getCause.nn.getMessage, "expected: a handler that fails")
      val failure = page.failing(page.button("fail").click())
      assertEquals(failure.getMessage, "expected: a handler that fails")
      page.button("add").click()
      assertEquals(page.one("#count").text, "1")
      assert(intercept[AssertionError](page.failing(page.button("add").click())).getMessage.nn.contains("Nothing has failed"))
    }
    val error = intercept[AssertionError](visiting(address = "/broken")(_ => ()))
    assert(error.getMessage.nn.contains("broken"), error.getMessage)
  }

  test("a half filled form is there again after a restart") {
    visiting(address = s"/client?key=${UUID.randomUUID()}") { page =>
      page.one("#name").enter("Anjunar and friends")
      page.one("#search").enter("a word")
      page.one("#password").enter("secret")
      page.button("add").click()
      page.all("input.contact").last.enter("Bea")
      page.button("toggle").click()
      page.one("#note-text").enter("call her")
      page.resume()
      assertEquals(page.one("#name").value, "Anjunar and friends")
      assertEquals(page.one("#greeting").text, "Hello Anjunar and friends")
      assertEquals(page.one("#search").value, "a word")
      assertEquals(page.one("#password").value, "") // is not kept
      assertEquals(page.all("input.contact").map(_.value), Seq("Ada", "Grace", "Bea"))
      assertEquals(page.one("#note-text").value, "call her")
      page.button("save").click()
      assertEquals(page.one("#log").text, "saved 4")
      page.resume()
      assertEquals(page.one("#name").value, "Anjunar and friends")
    }
  }

  test("an address may have an umlaut in it") {
    visiting(address = s"/Büro 7/client?key=${UUID.randomUUID()}") { page =>
      assert(page.address.startsWith("/B%C3%BCro%207/client?key="), page.address)
      page.one("#name").enter("Anjunar and friends")
      page.resume()
      assertEquals(page.one("#name").value, "Anjunar and friends")
    }
  }

  test("a page has no more files at once than a thousand, however small they are") {
    visiting(address = "/files") { page =>
      val field = page.one("#choose")
      page.attach(field, (1 to 1001).map(number => TestFile(s"$number.csv", "text/csv", ""))*)
      assertEquals(page.all("#taken li").size, 1000)
      assertEquals(page.one("#status").text, "TooMuch(1001.csv)")
      page.button("hide").click()
      page.button("hide").click()
      page.attach(page.one("#choose"), TestFile("again.csv", "text/csv", ""))
      assertEquals(page.all("#taken li").size, 1001)
    }
  }

  test("what the user enters has an end") {
    visiting(_.setMaxMessageSize(400000), s"/client?key=${UUID.randomUUID()}") { page =>
      page.one("#name").enter("x" * 200000)
      page.one("#search").enter("y" * 190000)
      page.one("#search").enter("z" * 201000)
      assertEquals(page.ending, Some("large"))
    }
  }

  test("an interruption loses nothing") {
    visiting() { page =>
      page.button("add").click()
      page.disconnect()
      page.button("add").click()
      assertEquals(page.one("#count").text, "1")
      page.reconnect()
      page.await(page.one("#count").text == "2")
    }
  }

  test("a user follows links and goes back") {
    visiting(address = "/routes") { page =>
      assertEquals(page.one("h1").text, "Home")
      page.link("list").click()
      page.await(page.title == "List" && page.exists("#row-7"))
      assertEquals(page.address, "/routes/list")
      assertEquals(page.headEntries.flatMap(_.attributes.toMap.get("content")), Seq("A long list"))
      page.link("Row 7").click()
      page.await(page.title == "Row 7")
      page.back()
      page.await(page.title == "List")
      page.back()
      page.await(page.one("h1").text == "Home")
      assertEquals(page.address, "/routes")
      page.forward()
      page.await(page.title == "List")
      page.one("#out").click()
      assertEquals((page.address, page.ending), ("/count", Some("left")))
    }
  }

  test("files come and go") {
    visiting(address = "/files") { page =>
      page.button("report").click()
      page.button("long").click()
      val Seq(report, long) = page.takeFiles(): @unchecked
      assertEquals((report.name, report.contentType, report.text), ("Bericht März 2026 (1).csv", "text/csv;charset=UTF-8", "Zeile;1\n"))
      assertEquals(long.content.length, TestFiles.Row.length * 100000)
      assertEquals(page.takeFiles(), Nil)
      assertEquals(page.failing(page.button("unwritable").click()).getMessage, "expected: a file that cannot be written")

      val file = TestFile("März.csv", "text/csv", "a;b")
      page.attach(page.one("#choose"), file, TestFile("b.exe", "application/octet-stream", "b"))
      assertEquals(page.one("#taken").text, s"März.csv text/csv 3 ${TestFiles.hash(file.content)}")
      assertEquals(page.one("#status").text, "NotAccepted(b.exe)")
      page.attach(page.one("#choose"), new TestFile("large.csv", "text/csv", new Array[Byte](3000001)))
      assertEquals(page.one("#status").text, "TooLarge(large.csv,3000000)")
    }
  }

  test("an island is a field that a test fills in place of its program") {
    visiting(_.addIslands(TestIslands.code), s"/island?key=${UUID.randomUUID()}") { page =>
      assertEquals(page.field("text").value, "Hello")
      page.field("text").enter("Hello to all")
      page.one("#note").fire("shouted", "loud")
      assertEquals(page.one("#log").text, "loud")
      page.resume()
      assertEquals(page.field("text").value, "Hello to all")
      page.button("save").click()
      assertEquals(page.one("#log").text, "saved 12 Hello to all")
    }
    visiting(_.addIslands(EmberInput.code), s"/document?key=${UUID.randomUUID()}") { page =>
      page.field("The offer").enter(TestDocuments.example("Dear Ada"))
      page.button("save").click()
      assert(page.one("#log").text.contains("Dear Ada"), page.one("#log").text)
    }
  }

  test("a table shows the rows that are in sight") {
    visiting(address = "/tables") { page =>
      page.one(".ui-table-viewport").showAs(640, 400)
      page.await(page.exists("[role=row]") && page.text.contains("Person 3"))
      page.button("to 3000").click()
      page.await(page.text.contains("Person 3000"))
      page.one("[role=gridcell]", "Person 3001").click()
      assertEquals(page.one("#selected").text, "3001")
    }
  }

  // --- an application with its sign-in and its services -----------------------------------------------------------------

  private object SignIn extends HttpServlet {
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = {
      request.getSession().setAttribute("user", request.getParameter("user").get)
      response.sendRedirect(Shop.Home)
    }
  }

  private object WhoIsIt extends HttpFilter {
    override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit = {
      request.getSession(false).flatMap(_.getAttribute("user")).foreach(user => request.setAuthentication(Authentication(user.toString, Authentication.FormAuth, Set("seller"))))
      if (request.remoteUser.isEmpty && request.servletPath != "/login") response.sendError(403) else chain.doFilter(request, response)
    }
  }

  private def shop(): TestSite = {
    val info = ServletCdi(TestServer.container).install(Servlets.deployment)
    info.addServlet(Servlets.servlet("login", SignIn).addMapping("/login"))
    info.addFilter(Servlets.filter("who", WhoIsIt).setAsyncSupported(true))
    info.addFilterUrlMapping("who", "/*", DispatcherType.Request)
    Remote.install(info, RemoteSettings().setName("shop").setPath(Shop.Home).setSecret(TestServer.Secret).setScopes(RemoteCdi(TestServer.container)))(Shop.of(TestServer.container))
    RemoteTestKit.deploy(info)
  }

  test("a whole application runs with its sign-in and its services") {
    val site = shop()
    try {
      val refused = intercept[AssertionError](site.open(Shop.Home))
      assert(refused.getMessage.nn.contains("403"), refused.getMessage)

      val ada   = site.browser()
      ada.language = "de"
      val first = ada.open("/login?user=ada")
      assertEquals(first.address, Shop.Home)
      assert(first.one("#who").text.startsWith("ada de"), first.one("#who").text)
      val second = ada.openView(s"${Shop.Home}/new", "shop")
      second.await(second.title == "New customer")
      second.button("Save").click()
      assert(second.text.contains("A customer has a name."), second.text)
      second.field("Name").enter("Testkit & Co")
      second.button("Save").click()
      second.await(second.title == "Customers")
      assert(second.one("#customers").text.contains("Testkit & Co"))

      // Two pages of one browser, and one of somebody else's.
      val bob = site.browser().open("/login?user=bob")
      first.button("click").click()
      first.button("Sign out").click()
      assertEquals(first.ending, Some("login"))
      second.await(second.ending.nonEmpty)
      assertEquals(second.ending, Some("login"))
      assertEquals(bob.ending, None)
      bob.close()
      assertEquals(bob.ending, Some("closed"))
    } finally site.stop()
  }
}
