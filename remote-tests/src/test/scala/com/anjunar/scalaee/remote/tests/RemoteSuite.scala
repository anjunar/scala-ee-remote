package com.anjunar.scalaee.remote.tests

import munit.FunSuite

import scala.concurrent.duration.*

/** The server's end over real sockets, with visitors that keep to the protocol and others that do not. */
class RemoteSuite extends FunSuite {
  private var server: TestServer = null.asInstanceOf[TestServer]

  override def beforeAll(): Unit = server = new TestServer(
    0,
    _.setGrace(1500.millis).setMaxPagesPerSession(3).setBusyWarning(1.second),
    _.setGrace(1500.millis).setMaxPagesPerSession(3).setMaxNodes(1500)
  )
  override def afterAll(): Unit = server.stop()

  private def visitor(user: String = ""): Visitor = {
    val visitor = new Visitor(server.address)
    if (user.nonEmpty) { val _ = visitor.get(s"/login?user=$user") }
    visitor
  }

  private def eventually(what: => Boolean, seconds: Int = 5): Unit = {
    val until = System.nanoTime + seconds * 1000000000L
    while (!what) {
      assert(System.nanoTime < until, "It did not come true.")
      Thread.sleep(20)
    }
  }

  // --- documents --------------------------------------------------------------------------------------------------------

  test("the document brings the player, its styles and a start along") {
    val document = visitor().get("/open", "Accept-Language" -> "fr, de-AT;q=0.8, en;q=0.5")
    assertEquals(document.statusCode, 200)
    assertEquals(document.headers.firstValue("Content-Type").get, "text/html;charset=UTF-8")
    assertEquals(document.headers.firstValue("Cache-Control").get, "private, no-cache")
    val html = document.body
    assert(html.contains("""<html lang="de">""") && html.contains("<title>Open</title>") && html.contains("Diese Seite braucht JavaScript."), html)
    assertEquals(
      document.headers.firstValue("Content-Security-Policy").get,
      "default-src 'self'; img-src 'self' data: blob:; style-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'self'"
    )
    // Ember writes styles itself.
    assert(visitor().get("/editors/document").headers.firstValue("Content-Security-Policy").get.contains("; style-src 'self' 'unsafe-inline'; "))
    assert(!html.contains("<style") && """<script[^>]*>[^<]""".r.findFirstIn(html).isEmpty)
    val script = """src="([^"]*)"""".r.findFirstMatchIn(html).get.group(1)
    val style  = """href="([^"]*)"""".r.findFirstMatchIn(html).get.group(1)
    for ((file, kind) <- Seq(script -> "text/javascript;charset=UTF-8", style -> "text/css;charset=UTF-8")) {
      val plain  = visitor().get(file)
      val zipped = visitor().get(file, "Accept-Encoding" -> "br, gzip")
      assertEquals(plain.headers.firstValue("Content-Type").get, kind)
      assertEquals(plain.headers.firstValue("Cache-Control").get, "public, max-age=31536000, immutable")
      assertEquals(zipped.headers.firstValue("Content-Encoding").get, "gzip")
      def length(of: java.net.http.HttpResponse[String]): Long = of.headers.firstValueAsLong("Content-Length").getAsLong
      assert(length(zipped) < length(plain), length(zipped))
      // The document of a version before.
      val older = visitor().get(file.replaceFirst("-[0-9a-f]+", "-0123456789abcdef"))
      assertEquals(older.body, plain.body)
      assertEquals(older.headers.firstValue("Cache-Control").get, "no-cache")
    }
  }

  test("what is no page is not found") {
    assertEquals(visitor().get("/open/favicon.ico", "Sec-Fetch-Dest" -> "image").statusCode, 404)
    assertEquals(visitor().get("/open/deep/address", "Sec-Fetch-Dest" -> "document").statusCode, 200)
    for (path <- Seq("/_remote", "/_remote/", "/_remote/other/start", "/_remote/open", "/_remote/open/elsewhere", "/_remote/player.js", "/_remote/open/start/more"))
      assertEquals(visitor().get(path).statusCode, 404, path)
    assertEquals(visitor().send("POST", "/_remote/open/start").statusCode, 405)
    assertEquals(visitor().send("POST", "/open").statusCode, 405)
    assertEquals(visitor().get("/_remote/open/socket").statusCode, 426)
  }

  test("a start is JSON that no cache keeps") {
    val start = visitor().get("/_remote/open/start")
    assertEquals(start.headers.firstValue("Content-Type").get.takeWhile(_ != ';'), "application/json")
    assertEquals(start.headers.firstValue("Cache-Control").get, "no-store")
    assertEquals(Visitor.read(start.body).socket, "/_remote/open/socket")
  }

  // --- pages ------------------------------------------------------------------------------------------------------------

  test("a page is what its browser asked for, and answers") {
    val line = visitor().open("/open/some/page?x=1&y=ä".replace("ä", "%C3%A4"))
    line.expectBatch("/open/some/page?x=1&y=%C3%A4 de Europe/Berlin 1200x800 nobody")
    line.click("add")
    line.expectBatch("\"1\"")
    // A message that comes twice counts once.
    val again = line.message("add")
    line.say(again)
    line.expectBatch("\"2\"")
    line.say(again)
    line.click("add")
    line.expectBatch("\"3\"")
    line.say("bye")
    assertEquals(line.reason(), "gone")
  }

  test("a page goes on over another connection, and ends when nobody comes back") {
    val browser = visitor()
    val line    = browser.open("/open")
    line.expectBatch("\"add\"")
    line.click("add")
    line.expectBatch("\"1\"")
    // The answer to the last click is lost with the connection.
    val shown = line.applied
    line.click("add")
    Thread.sleep(100)
    line.cut()
    Thread.sleep(300)
    val back = browser.connect("/_remote/open/socket")
    back.hello(browser.start("/open").ticket, "/open", "page" -> line.page, "applied" -> shown.toString)
    assertEquals(back.expect("welcome"), s"welcome\npage: ${line.page}")
    back.expectBatch("\"2\"")
    back.all.prependAll(line.all)
    assertEquals(server.forAll.connected, 1)
    val before = server.living
    back.cut()
    eventually(server.forAll.size == 0)
    eventually(server.living == before - 1)
    val late = browser.connect("/_remote/open/socket")
    late.hello(browser.start("/open").ticket, "/open", "page" -> line.page, "applied" -> shown.toString)
    // Who comes later gets another page, in the place of the one that is gone.
    assert(!late.expect("welcome").contains(line.page))
    late.expectBatch("\"add\"")
    late.say("bye")
    eventually(server.forAll.size == 0)
  }

  test("a connection that breaks before its page is there leaves none behind") {
    val browser = visitor()
    val start   = browser.start("/open")
    val before  = server.living
    (1 to 100).foreach { _ =>
      val line = browser.connect(start.socket)
      line.hello(start.ticket, "/open")
      line.cut()
    }
    eventually(server.forAll.size == 0, seconds = 10)
    eventually(server.living == before)
  }

  test("a second connection takes the page over") {
    val browser = visitor()
    val line    = browser.open("/open")
    line.expectBatch("\"add\"")
    val next = browser.connect("/_remote/open/socket")
    next.hello(browser.start("/open").ticket, "/open", "page" -> line.page, "applied" -> "1")
    next.expect("welcome")
    assertEquals(line.reason(), "elsewhere")
    Thread.sleep(200)
    next.all ++= line.all
    next.click("add")
    next.expectBatch("\"1\"")
    next.say("bye")
  }

  test("a browser that is gone says so, and the page ends at once") {
    val line = visitor().open("/open")
    line.expectBatch("\"add\"")
    val before = server.living
    line.say("bye")
    eventually(server.living == before - 1)
  }

  test("the connection is alive while a handler takes long, and the log says that it does") {
    val warnings = Logs.during {
      val line = visitor().open("/open")
      line.expectBatch("\"add\"")
      line.click("slow")
      Thread.sleep(200)
      line.say("ping")
      line.expect("pong", seconds = 1)
      line.expectBatch("\"slow\"")
      line.say("bye")
    }
    assert(warnings.exists(_.contains("has been busy for")), warnings)
    assertEquals(warnings.count(_.contains("has been busy for")), 1)
  }

  test("a handler that fails is told, and the page goes on") {
    val line = visitor().open("/open")
    line.expectBatch("\"add\"")
    line.click("fail")
    line.expect("failed")
    line.click("add")
    line.expectBatch("\"1\"")
    line.say("bye")
  }

  test("a page that cannot be built ends") {
    val browser = visitor()
    val start   = browser.start("/open")
    val line    = browser.connect(start.socket)
    line.hello(start.ticket, "/open/broken")
    line.expect("welcome")
    assertEquals(line.reason(), "broken")
    line.expect("closed 1000")
    eventually(server.forAll.size == 0)
  }

  // --- who may ----------------------------------------------------------------------------------------------------------

  test("nobody gets in who is not signed in") {
    assertEquals(visitor().get("/").statusCode, 403)
    assertEquals(visitor().get("/_remote/app/start").statusCode, 403)
    val refused = intercept[java.util.concurrent.ExecutionException](visitor().connect("/_remote/app/socket"))
    assert(refused.getCause.isInstanceOf[java.net.http.WebSocketHandshakeException], refused)
  }

  test("a page belongs to who opened it") {
    val ada  = visitor("ada")
    val line = ada.open("/")
    line.expectBatch(" ada\"")
    val eve = visitor("eve")
    // With her own ticket, and with one she has found.
    val own = eve.connect("/_remote/app/socket")
    own.hello(eve.start("/").ticket, "/", "page" -> line.page, "applied" -> "1")
    // It is another page, and her own.
    assert(!own.expect("welcome").contains(line.page))
    own.expectBatch(" eve\"")
    own.say("bye")
    val found = eve.connect("/_remote/app/socket")
    found.hello(ada.start("/").ticket, "/")
    assertEquals(found.reason(), "ticket")
    // The same user at another browser is somebody else, too.
    val elsewhere = visitor("ada")
    val other     = elsewhere.connect("/_remote/app/socket")
    other.hello(elsewhere.start("/").ticket, "/", "page" -> line.page, "applied" -> "1")
    assert(!other.expect("welcome").contains(line.page))
    other.expectBatch(" ada\"")
    other.say("bye")
    line.click("add")
    line.expectBatch("\"1\"")
    line.say("bye")
  }

  test("a page ends with its session") {
    val ada  = visitor("ada")
    val line = ada.open("/")
    line.expectBatch(" ada\"")
    val _ = ada.get("/logout")
    assertEquals(line.reason(), "login")
    eventually(server.forUsers.size == 0)
  }

  test("a page ends when somebody else signs in with its session") {
    val ada  = visitor("ada")
    val line = ada.open("/")
    line.expectBatch(" ada\"")
    val _ = ada.get("/login?user=eve")
    val next = ada.open("/")
    next.expectBatch(" eve\"")
    assertEquals(line.reason(), "login")
    next.say("bye")
    eventually(server.forUsers.size == 0)
  }

  test("a page of another origin does not connect") {
    val refused = intercept[java.util.concurrent.ExecutionException](visitor().connect("/_remote/open/socket", "Origin" -> "https://example.org"))
    assert(refused.getCause.isInstanceOf[java.net.http.WebSocketHandshakeException], refused)
  }

  // --- limits -----------------------------------------------------------------------------------------------------------

  test("a browser has so many pages and no more") {
    val ada   = visitor("ada")
    val lines = (1 to 3).map(_ => ada.open("/"))
    val start = ada.start("/")
    val more  = ada.connect(start.socket)
    more.hello(start.ticket, "/")
    assertEquals(more.reason(), "limit")
    val eve = visitor("eve").open("/")
    lines.head.say("bye")
    eventually(server.forUsers.size == 3)
    (lines.tail ++ Seq(ada.open("/"), eve)).foreach(_.say("bye"))
    eventually(server.forUsers.size == 0)
  }

  test("a page that becomes too large ends") {
    val line = visitor("ada").open("/")
    line.expectBatch("\"many\"")
    line.click("many")
    assertEquals(line.reason(), "limit")
    eventually(server.forUsers.size == 0)
  }

  // --- strangers --------------------------------------------------------------------------------------------------------

  test("what no player says ends the connection, and opens nothing") {
    val browser = visitor()
    val start   = browser.start("/open")
    def said(messages: String*): String = {
      val line = browser.connect(start.socket)
      messages.foreach(line.say)
      line.reason()
    }
    def greeted(more: (String, String)*): String = {
      val line = browser.connect(start.socket)
      line.hello(start.ticket, "/open", more*)
      line.reason()
    }
    val size = server.forAll.size
    for (message <- Seq("[1,0,[]]", "[", "", "\n", "bye", "goodbye", "something", "{}")) assertEquals(said(message), "protocol", message)
    assertEquals(greeted("version" -> "0.9"), "version")
    for (ticket <- Seq("", ".", "x", "99999999999999.x", start.ticket.dropRight(1), "1" + start.ticket, "0." + start.ticket.dropWhile(_ != '.').tail))
      assertEquals(greeted("ticket" -> ticket), "ticket", ticket)
    for (address <- Seq("//example.org/open", "https://example.org/", "open", "/\\open", "/open/ x", "/open/" + "x" * 9000))
      assertEquals(greeted("address" -> address), "protocol", address)
    assertEquals(greeted("language" -> "de\"><script>"), "protocol")
    assertEquals(greeted("zone" -> "Europe Berlin"), "protocol")
    for (window <- Seq("", "1", "1x", "-1x1", "1x1x1", "9999999999x1")) assertEquals(greeted("window" -> window), "protocol", window)
    assertEquals(greeted("page" -> "unknown", "applied" -> "0", "window" -> ""), "protocol")
    assertEquals(server.forAll.size, size)
  }

  test("a page whose browser says what cannot be ends, and no other") {
    val honest = visitor().open("/open")
    honest.expectBatch("\"add\"")
    for (message <- Seq("[1,99,[]]", "[5,1,[]]", "[1,1,[],\"click\"]", "[1,1,[[]]]", "[1,1", "[-1,1,[]]", "hello", "welcome")) {
      val line = visitor().open("/open")
      line.expectBatch("\"add\"")
      line.say(message)
      assertEquals(line.reason(), "protocol", message)
    }
    // A return with a batch that never was.
    val browser = visitor()
    val line    = browser.open("/open")
    line.expectBatch("\"add\"")
    val back = browser.connect("/_remote/open/socket")
    back.hello(browser.start("/open").ticket, "/open", "page" -> line.page, "applied" -> "77")
    back.expect("welcome")
    assertEquals(back.reason(), "protocol")
    for (page <- Seq(line, honest)) {
      page.click("add")
      page.expectBatch("\"1\"")
    }
    line.say("bye")
    honest.say("bye")
    eventually(server.forAll.size == 0)
  }

  test("a message that is too long closes the connection, and the page waits") {
    val line = visitor().open("/open")
    line.expectBatch("\"add\"")
    line.say(s"""[1,1,[5,1,"${"x" * 600000}"],"input",[],5,0]""")
    line.expect("closed 1009")
    eventually(server.forAll.size == 0) // the grace period
  }

  test("who says more than anybody types is heard later") {
    val line  = visitor().open("/open/chatty")
    line.expectBatch("\"add\"")
    val start = System.nanoTime
    (1 to 600).foreach(_ => line.say("ping"))
    (1 to 600).foreach(_ => line.expect("pong"))
    val millis = (System.nanoTime - start) / 1000000
    assert(millis > 900 && millis < 2500, millis) // 400 at once, then 200 in a second
    line.say("bye")
  }

  test("elements and rules that are not there do nothing") {
    val line = visitor().open("/open")
    line.expectBatch("\"add\"")
    line.say("""[1,1,[4711,1,"x"],"click",[0,0,1,1],4711,0,4712,99]""")
    line.expectBatch("[2,1")
    line.say("bye")
  }
}
