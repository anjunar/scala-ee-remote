package com.anjunar.scalaee.remote.tests

import munit.FunSuite

import scala.concurrent.duration.*

/** Pages that end and are built again with what the browser has kept (docs/ARCHITECTURE.md 5.4), without the browser: what
  * it shows meanwhile is npm/browser-tests/test/resume.spec.mjs.
  */
class ResumeSuite extends FunSuite {
  private var server: TestServer = null.asInstanceOf[TestServer]

  override def beforeAll(): Unit = server = new TestServer(
    0,
    _.setGrace(1.second).setMaxStateSize(4000),
    _.setMaxPagesPerSession(2).setHiddenFor(1500.millis).setFormMapper(TestForms.mapper)
  )
  override def afterAll(): Unit = server.stop()

  private var keys = 0
  private def client(within: String = "/open"): String = { keys += 1; s"$within/client?key=resume-$keys" }

  private def visitor(user: String = ""): Visitor = {
    val visitor = new Visitor(server.address)
    if (user.nonEmpty) { val _ = visitor.get(s"/login?user=$user") }
    visitor
  }

  private def start(visitor: Visitor, path: String): Visitor.Start = visitor.start(path.takeWhile(_ != '?'))
  private def open(visitor: Visitor, path: String, more: (String, String)*): Visitor#Line = visitor.open(path, start(visitor, path), more*)

  /** A page in which something was entered, and its state. */
  private def entered(visitor: Visitor, path: String, name: String = "Mine"): (Visitor#Line, String) = {
    val line = open(visitor, path)
    line.expectBatch("\"search\"")
    line.enter("name", name)
    (line, line.state())
  }

  test("a page that is gone is built again with its state, under another name") {
    val browser      = visitor()
    val path         = client()
    val (line, text) = entered(browser, path)
    line.say("bye")
    val next = open(browser, path, "page" -> line.page, "applied" -> "7", "state" -> text)
    assertNotEquals(next.page, line.page)
    assert(next.expect("[").contains("\"Mine\""))
    // It is written anew for the page that has it now.
    assertNotEquals(next.state(), text)
    // Nobody has to say that it is back: it has been on the screen all the time.
    assert(!next.all.mkString.contains("ui-form-notice"))
    next.say("bye")
    val reloaded = open(browser, path, "state" -> text)
    assert(reloaded.expect("[").contains("ui-form-notice"))
    reloaded.say("bye")
  }

  test("a state is good for its user, its address and this server") {
    val ada       = visitor("ada")
    val path      = client("/desk")
    val (_, text) = entered(ada, path)
    val eve       = open(visitor("eve"), path, "state" -> text)
    val first     = eve.expect("[")
    assert(first.contains("Anjunar") && !first.contains("Mine"))
    // The browser has something that is no use to anybody.
    assertEquals(eve.state(), "")
    val elsewhere = open(visitor("ada"), "/other/client", "state" -> text)
    assert(!elsewhere.expect("[").contains("Mine"))
    val browser = visitor("ada")
    val from    = start(browser, path)
    val line    = browser.connect(from.socket)
    line.hello(from.ticket, path, "state" -> (text.dropRight(1) + "?"))
    assert(line.expect("welcome").endsWith("\nlost: all"))
    assertEquals(line.state(), "")
  }

  test("the state follows what is entered, once a while, and is empty when nothing is left") {
    val line = open(visitor(), client())
    line.expectBatch("\"search\"")
    assert(line.isSilent("state", 800))
    line.enter("name", "M")
    val first = line.state()
    for (length <- 2 to 6) line.enter("name", "Meiers".take(length))
    val second = line.state()
    assertNotEquals(second, first)
    assert(line.isSilent("state", 900))
    line.enter("name", "Anjunar")
    assertEquals(line.state(), "")
    line.say("bye")
  }

  test("more than the browser is to keep stays out, and the rest does not") {
    val browser = visitor()
    val path    = client()
    val line    = open(browser, path)
    line.expectBatch("\"search\"")
    line.enter("search", "Ada")
    line.enter("name", scala.util.Random(1).alphanumeric.take(9000).mkString)
    var text = line.state()
    if (!line.isSilent("state", 900)) text = ""
    line.say("bye")
    if (text.isEmpty) text = line.state()
    assert(text.nonEmpty && text.length <= 4000, text.length)
    // The user hears of it.
    val from = start(browser, path)
    val next = browser.connect(from.socket)
    next.hello(from.ticket, path, "state" -> text)
    assert(next.expect("welcome").endsWith("\nlost: some"))
    val page = next.expect("[")
    assert(page.contains("searching 'Ada'") && page.contains("\"Anjunar\""), page)
    next.say("bye")
  }

  test("a form that is not there says so once, and what it had goes with the address") {
    val browser      = visitor()
    val path         = client()
    val (line, text) = entered(browser, path)
    line.click("issue")
    line.expectBatch("issued")
    line.say("bye")
    val next = open(browser, path, "state" -> text)
    assert(next.expect("[").contains("This is issued"))
    assert(next.state().nonEmpty)
    next.expect("left")
    next.move("/open/elsewhere")
    assertEquals(next.state(), "")
    next.say("bye")
  }

  test("a hidden page is let go with its state; one that has to stay is not") {
    val ada          = visitor("hidden")
    val path         = client("/desk")
    val (line, text) = entered(ada, path)
    val staying      = open(ada, path)
    staying.expectBatch("\"search\"")
    staying.click("stay")
    line.say("hidden")
    staying.say("hidden")
    assertEquals(line.reason(), "parked")
    assert(staying.isSilent("goodbye", 2500))
    val next = open(ada, path, "page" -> line.page, "applied" -> "1", "hidden" -> "yes", "state" -> text)
    assert(next.expect("[").contains("\"Mine\""))
    // It is hidden from the beginning.
    assertEquals(next.reason(), "parked")
    staying.say("bye")
  }

  test("of too many pages the one goes that nobody has seen for the longest time") {
    val ada    = visitor("many")
    val first  = open(ada, client("/desk"))
    val second = open(ada, client("/desk"))
    second.say("hidden")
    Thread.sleep(50)
    first.say("hidden")
    Thread.sleep(50)
    val third = open(ada, client("/desk"))
    assertEquals(second.reason(), "parked")
    first.say("visible")
    val from   = start(ada, "/")
    val fourth = ada.connect(from.socket)
    fourth.hello(from.ticket, "/")
    assertEquals(fourth.reason(), "limit")
    assert(first.isSilent("goodbye", 100))
    first.say("bye")
    third.say("bye")
  }

  test("a server that stops gives each page its state first") {
    val short = new TestServer(0)
    try {
      val browser = new Visitor(short.address)
      val path    = client()
      val line    = open(browser, path)
      line.expectBatch("\"search\"")
      line.enter("name", "M")
      line.state()
      // Sooner than the next look at the page would be.
      line.enter("name", "Mine")
      line.expectBatch("Hello Mine")
      short.stopDeployment()
      val text = line.state()
      assertEquals(line.reason(), "stop")
      val next = open(visitor(), path, "state" -> text)
      assert(next.expect("[").contains("\"Mine\""))
      next.say("bye")
    } finally short.stop()
  }
}
