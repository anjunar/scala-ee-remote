package com.anjunar.scalaee.remote.tests

import munit.FunSuite

/** Pages with CDI (docs/ARCHITECTURE.md 7.4): their request, the browser's session, and calls that carry on who is there. */
class ShopSuite extends FunSuite {
  private var server: TestServer = null.asInstanceOf[TestServer]
  override def beforeAll(): Unit = server = new TestServer(0)
  override def afterAll(): Unit  = server.stop()

  private def visitor(user: String): Visitor = {
    val visitor = new Visitor(server.address)
    val _       = visitor.get(s"/login?user=$user")
    visitor
  }

  private def eventually(what: => Boolean): Unit = {
    val until = System.nanoTime + 5000000000L
    while (!what) { assert(System.nanoTime < until, "It did not come true."); Thread.sleep(20) }
  }

  test("a page has a request of its own and the browser's session, in every turn") {
    val ada    = visitor("ada")
    val first  = ada.open("/shop/new?x=1")
    first.expectBatch("ada en /shop/new")
    val visit  = OneVisit.numbers.get
    val second = ada.open("/shop")
    // Its document was written in a request of its own, and is over.
    second.expectBatch(s"\"${visit + 2}\"")
    // The same request in the next turn, the session's bean in both pages.
    first.click("click")
    first.expectBatch("\"1\"")
    first.click("click")
    first.expectBatch("\"2\"")
    first.click("later")
    first.expectBatch(s"later $visit 4") // two pages and their documents
    first.click("ask")
    first.expectBatch(s"asked ada $visit")
    val bob = visitor("bob").open("/shop")
    bob.expectBatch("bob en /shop")
    bob.click("later")
    bob.expectBatch(s"later ${visit + 4} 2")
    // The request ends with the page.
    val ended = Shop.ended.get
    first.say("bye")
    eventually(Shop.ended.get == ended + 1)
    second.click("click")
    second.expectBatch("\"1\"")
  }

  test("who signs out in a page ends all pages of the browser, and nobody else's") {
    val ada    = visitor("ada")
    val first  = ada.open("/shop")
    val second = ada.open("/shop/new")
    val bob    = visitor("bob").open("/shop")
    first.expectBatch("sign-out")
    second.expectBatch("sign-out")
    bob.expectBatch("sign-out")
    val ended  = Shop.ended.get
    first.click("sign-out")
    assertEquals(first.reason(), "login")
    assertEquals(second.reason(), "login")
    eventually(Shop.ended.get == ended + 2)
    bob.click("click")
    bob.expectBatch("\"1\"")
    assert(ada.get("/shop").body.contains("Sign in"))
  }

  test("a session that ended between the handshake and the hello opens no page") {
    val ada  = visitor("ada")
    val from = ada.start("/shop")
    val line = ada.connect(from.socket)
    val _    = ada.get("/logout")
    line.hello(from.ticket, "/shop")
    assertEquals(line.reason(), "login")
    eventually(server.shop.connected == server.shop.size)
  }
}
