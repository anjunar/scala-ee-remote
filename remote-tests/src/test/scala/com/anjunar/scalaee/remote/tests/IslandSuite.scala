package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.remote.internal.RemoteWord
import com.anjunar.scalaee.remote.{IslandCode, Remote, RemoteSettings}
import com.anjunar.scalaee.servlet.container.Servlets
import munit.FunSuite

/** Islands of a page: their code comes from the server, and what is in them may be long (docs/ARCHITECTURE.md 7.6). What
  * they are in a browser is npm/browser-tests/test/islands.spec.mjs.
  */
class IslandSuite extends FunSuite {
  private var server: TestServer = null.asInstanceOf[TestServer]
  override def beforeAll(): Unit = server = new TestServer(0, _.setMaxMessageSize(600000))
  override def afterAll(): Unit  = server.stop()

  private def visitor: Visitor = new Visitor(server.address)

  private def open(path: String): Visitor#Line = {
    val browser = visitor
    browser.open(path, browser.start("/open"))
  }

  private def parts(message: String, length: Int): Seq[String] =
    if (message.length <= length) Seq(RemoteWord.LastPart + message)
    else {
      val (part, rest) = message.splitAt(if (message(length - 1).isHighSurrogate) length - 1 else length)
      (RemoteWord.Part + part) +: parts(rest, length)
    }

  test("a page with an island says where its code is, and the server gives it out") {
    val line    = open("/open/island")
    val batch   = line.expect("[")
    val script  = """"type","module","src","([^"]+)"""".r.findFirstMatchIn(batch).get.group(1)
    val styles  = """"rel","stylesheet","href","([^"]+)"""".r.findFirstMatchIn(batch).get.group(1)
    assert(script.matches("/_remote/note-[0-9a-f]{16}\\.js") && styles.matches("/_remote/note-0-[0-9a-f]{16}\\.css"), batch)
    val program = visitor.get(script)
    assertEquals(program.statusCode, 200)
    assertEquals(program.headers.firstValue("Content-Type").get, "text/javascript;charset=UTF-8")
    assert(program.headers.firstValue("Cache-Control").get.contains("immutable") && program.body.contains("test-note"))
    assertEquals(visitor.get(styles).headers.firstValue("Content-Type").get, "text/css;charset=UTF-8")
    // The one of another release: it is the one of this release, for this once.
    val other = visitor.get("/_remote/note-0123456789abcdef.js")
    assertEquals(other.headers.firstValue("Cache-Control").get, "no-cache")
    assert(other.body.contains("test-note"))
    for (path <- Seq("note.js", "note-1-0123456789abcdef.css", "notes-0123456789abcdef.js", "note-0-0123456789abcdef.js"))
      assertEquals(visitor.get(s"/_remote/$path").statusCode, 404, path)
    assertEquals(visitor.send("POST", script).statusCode, 405)
    line.say("bye")
  }

  test("a page with an island whose code nobody gives out says what is missing") {
    val browser = visitor
    val from    = browser.start("/open")
    val line    = browser.connect(from.socket)
    val logs    = Logs.during {
      line.hello(from.ticket, "/open/island?unknown=yes")
      assertEquals(line.reason(), "broken")
    }
    assert(logs.exists(_.contains("RemoteSettings.addIslands")), logs)
  }

  test("two codes of one name are no deployment") {
    val info = Servlets.deployment
    Remote.install(info, RemoteSettings().setAnonymous(true).addIslands(TestIslands.code, TestIslands.code))(TestPages.of)
    Remote.install(info, RemoteSettings().setName("two").setPath("/two").setAnonymous(true).addIslands(TestIslands.code))(TestPages.of)
    val error = intercept[IllegalArgumentException] {
      Remote.install(info, RemoteSettings().setName("three").setPath("/three").setAnonymous(true).addIslands(IslandCode("note", getClass, "note.js")))(TestPages.of)
    }
    assert(error.getMessage.contains("'note'"))
    intercept[IllegalArgumentException](IslandCode("player", getClass, "note.js"))
    intercept[IllegalStateException](Remote.install(Servlets.deployment, RemoteSettings().addIslands(IslandCode("none", getClass, "none.js")))(TestPages.of))
  }

  test("a long text comes in parts, each of which is answered") {
    val line = open("/open/island?key=long")
    line.expectBatch("\"note\"")
    val text = "Straße 🦊 ".repeat(30000)
    val all  = parts(line.edit("note", text), 100000)
    assertEquals(all.size, 4)
    all.foreach { part =>
      line.say(part)
      if (part.startsWith(RemoteWord.Part)) line.expect("pong")
    }
    line.expectBatch(s"\"${text.length}\"")
    // What follows is a change of it.
    line.say(line.edit("note", s"""[0,${text.length},"Die "]""", isText = false))
    line.expectBatch(s"\"${text.length + 4}\"")
    line.say("bye")
  }

  test("what is too long ends the page, and something between the parts does") {
    val line = open("/open/island?key=longer")
    line.expectBatch("\"note\"")
    line.say("+[" + "a" * 299999)
    line.expect("pong")
    line.say("+" + "a" * 300001)
    assertEquals(line.reason(), "large")
    val other = open("/open/island?key=longer")
    other.expectBatch("\"note\"")
    other.say("+[1,1,")
    other.expect("pong")
    other.say("ping")
    assertEquals(other.reason(), "protocol")
    // Nobody says so much before the hello either.
    val browser = visitor
    val none    = browser.connect(browser.start("/open").socket)
    for (_ <- 1 to 2) none.say("+" + "a" * 299999)
    none.say("+" + "a" * 299999)
    assertEquals(none.reason(), "large")
  }
}
