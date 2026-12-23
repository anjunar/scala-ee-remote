package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.dsl.DslLayer.render
import com.anjunar.scalaee.ui.forms.IslandInput
import com.anjunar.scalaee.ui.forms.IslandInput.islandInput
import com.anjunar.scalaee.ui.html.Body.body
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.Head.head
import com.anjunar.scalaee.ui.html.Island.{give, island}
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.{DocumentHead, HeadEntry, Html}
import com.anjunar.scalaee.ui.remote.testkit.Mirror
import com.anjunar.scalaee.ui.statement.when
import com.anjunar.scalaee.websocket.CloseCodes
import org.scalatest.funsuite.AsyncFunSuite

import scala.concurrent.duration.DurationInt
import scala.concurrent.{ExecutionContext, Future}

/** What a program in the browser fills, and the long texts that come from there (16.13). */
class IslandSpec extends AsyncFunSuite {
  import TestBrowser.until

  override implicit def executionContext: ExecutionContext = ExecutionContext.global

  private final class Document(content: AbstractComponent ?=> Unit) extends Html {
    override def compose(): Unit = {
      DocumentHead.provide(new DocumentHead)(using this)
      render(this) {
        head {}
        body(content)
      }
    }
  }
  private def open(settings: RemoteSettings = RemoteSettings.default)(content: AbstractComponent ?=> Unit): Future[TestBrowser] = {
    val browser = new TestBrowser(new RemoteUi(_ => new Document(content), settings))
    until(browser.read().trees > 0).map(_ => browser)
  }

  private def values(browser: TestBrowser, node: Mirror.Element, told: String, kind: String = "input", more: String = ""): Unit =
    browser.event(node, kind, s""","values":[[${browser.mirror.numberOf(node)},$told]]$more""")

  test("an island gets its properties, its code is in the head as long as it is there, and it tells its events") {
    val points = Property("[1,2]")
    val month  = Property("none")
    val shows  = Property(true)
    for {
      browser <- open() {
        when(shows) {
          island("sales-chart", HeadEntry.module("/charts.js"), HeadEntry.styleSheet("/charts.css")) {
            give("points", points)
            give("columns", 3)
            on("picked")(event => { month.set(event.detail); points.set("[3]") })
            on("moved", EventRule.any.throttle(200.millis))(event => month.set(event.detail))
          }
        }
        island("sales-map", HeadEntry.module("/charts.js")) { on("closed")(_ => shows.set(false)) }
        text(month) {}
      }
      chart = browser.mirror.find("sales-chart").head
      code  = () => (browser.mirror.find("script") ++ browser.mirror.find("link")).map(entry => entry.attribute("src") + entry.attribute("href"))
      _     = assert(chart.properties.toMap == Map("points" -> "[1,2]", "columns" -> 3))
      _     = assert(chart.children.isEmpty)
      _     = assert(code() == Vector("/charts.js", "/charts.css"))
      // The browser spares the page what comes too often.
      _     = assert(chart.listeners == Vector("picked", Vector("moved", EventRule.Throttle, Vector.empty, "", 200)))
      _     = browser.event(chart, "picked", ""","data":"May"""")
      _     = browser.read()
      _     = assert(browser.mirror.text == "May" && chart.properties("points") == "[3]")
      _     = browser.event(browser.mirror.find("sales-map").head, "closed")
      _     = browser.read()
    } yield assert(browser.mirror.find("sales-chart").isEmpty && code() == Vector("/charts.js"))
  }

  test("an island with a value is a field, which the page may close, and what happens within it is not its own") {
    var note: IslandInput = null
    for {
      browser <- open() { note = islandInput("a-note", "note", standalone = true) {} }
      shown    = browser.mirror.find("a-note").head
      _        = assert(shown.attribute("name") == "note" && shown.properties("value") == "")
      _        = assert(shown.rules("input") == Vector(Vector(EventRule.OnlySelf | EventRule.Debounce, Vector.empty, "", 500)))
      _        = values(browser, shown, "\"Hello\"")
      _        = assert(note.value.get == "Hello" && note.dirtyProperty.get)
      // The browser has it already.
      _        = assert(!browser.read().texts.last.contains("Hello"))
      _        = browser.event(shown, "input", ""","inner":1""")
      _        = values(browser, shown, "\"Hello you\"", more = ""","inner":1""")
      _        = assert(note.value.get == "Hello")
      _        = browser.event(shown, "blur", ""","alone":1""")
      _        = assert(note.value.get == "Hello you")
      _        = note.environment.dispatcher.turn(note.editableProperty.set(false))
      _       <- until(browser.read().mirror.find("a-note").head.properties("readOnly") == true)
      _        = values(browser, shown, "\"no\"")
    } yield assert(note.value.get == "Hello you")
  }

  test("a long text comes once, and then what is new in it") {
    var note: IslandInput = null
    val long              = "\uD83D\uDE00" * 600
    for {
      browser <- open() { note = islandInput("a-note", "note", standalone = true) {} }
      shown    = browser.mirror.find("a-note").head
      _        = values(browser, shown, s"\"$long\"")
      _        = values(browser, shown, "1200,0,\"!\"")
      _        = assert(note.value.get == long + "!")
      // In the middle of a character, as any two texts may differ.
      _        = values(browser, shown, "601,599,\"\\ude01\"")
      _        = assert(note.value.get == "\uD83D\uDE00" * 300 + "\uD83D\uDE01" + "\uD83D\uDE00" * 299 + "!")
      // What the page makes of it has nothing to do with what the browser has told.
      _        = note.environment.dispatcher.turn(note.value.set("short"))
      _        = values(browser, shown, "2,1197,\"\"")
      _        = assert(note.value.get == "\uD83D\uDE00" * 299 + "\uD83D\uDE01" + "\uD83D\uDE00" * 299 + "!")
      _        = values(browser, shown, "0,0,\"new\"")
      _        = assert(note.value.get == "new")
      _        = assert(browser.read().session.isOpen)
      // That is short: the browser tells all of the next one.
      _        = values(browser, shown, "3,0,\"!\"")
    } yield assert(note.value.get == "new" && browser.session.closed.exists(_.code == CloseCodes.TooBig))
  }

  test("what cannot be in a text is none, and ends the page") {
    Future.sequence(Seq("1500,501,\"a\"", "1073741823,1073741823,\"a\"").map { told =>
      var note: IslandInput = null
      open() { note = islandInput("a-note", "note", standalone = true) {} }.map { browser =>
        val shown = browser.mirror.find("a-note").head
        values(browser, shown, s"\"${"x" * 2000}\"")
        values(browser, shown, told)
        assert(note.value.get == "x" * 2000 && browser.session.closed.exists(_.code == CloseCodes.TooBig))
      }
    }).map(_ => succeed)
  }

  test("the long texts of a page have a limit altogether, for as long as their fields are there") {
    val shows                               = Property(true)
    var (one, two): (IslandInput, IslandInput) = (null, null)
    for {
      browser <- open(RemoteSettings.default.withLongestText(5000)) {
        one = islandInput("a-note", "one", standalone = true) {}
        when(shows) { two = islandInput("a-note", "two", standalone = true) {} }
      }
      first    = browser.mirror.find("a-note").head
      _        = values(browser, browser.mirror.find("a-note")(1), s"\"${"b" * 2000}\"")
      _        = values(browser, first, s"\"${"a" * 3000}\"")
      _        = one.environment.dispatcher.turn(shows.set(false))
      _       <- until(browser.read().mirror.find("a-note").size == 1)
      _        = values(browser, first, s"3000,0,\"${"a" * 2000}\"")
      _        = assert(one.value.get.length == 5000 && browser.read().session.isOpen)
      _        = values(browser, first, "5000,0,\"a\"")
    } yield assert(browser.session.closed.exists(_.code == CloseCodes.TooBig) && one.isDisposed)
  }

  test("a long message comes in parts, which the page answers one by one, and no longer than it takes") {
    var note: IslandInput = null
    val long              = "Zwölf Zeichen \uD83E\uDD8A \n" * 2000
    for {
      browser <- open(RemoteSettings.default.withLongestText(40_000)) { note = islandInput("a-note", "note", standalone = true) {} }
      message  = s"""{"n":1,"on":${browser.mirror.numberOf(browser.mirror.find("a-note").head)},"type":"input","values":[[${browser.mirror.numberOf(browser.mirror.find("a-note").head)},${new JsonText().string(long)}]]}"""
      parts    = RemoteEndpoint.inParts(message)
      _        = assert(parts.size == 3 && parts.forall(_.getBytes("UTF-8").length < 64 * 1024))
      _        = parts.foreach(browser.tell)
      _        = assert(note.value.get == long)
      _        = assert(browser.read().texts.count(_ == """{"pong":true}""") == parts.size - 1)
      _        = assert(RemoteEndpoint.inParts("{}") == Vector("{}"))
      _        = (1 to 6).foreach(_ => if (browser.session.isOpen) browser.tell("+" + "x" * 16_000))
    } yield assert(browser.session.closed.exists(_.code == CloseCodes.TooBig))
  }
  test("before there is a page, a message is no longer than one that asks for a page") {
    val ui       = new RemoteUi(_ => new Document(text("page") {}))
    val asking   = new TestSession
    val flooding = new TestSession
    val state    = "s" * 131_200
    val endpoint = new TestEndpoint(ui, None)
    RemoteEndpoint.inParts(s"""{"open":"/","state":"$state"}""").foreach(endpoint.message(_, asking))
    val other = new TestEndpoint(ui, None)
    val taken = (1 to 1000).takeWhile { _ => other.message("+" + "x" * 16_000, flooding); flooding.isOpen }.size
    assert(asking.isOpen && ui.size == 1)
    assert(taken == 12 && flooding.closed.exists(_.code == CloseCodes.TooBig))
  }

  test("a connection that asks for no page is none for long") {
    val ui      = new RemoteUi(_ => new Document(text("page") {}))
    def connect(): (RemoteEndpoint, TestSession) = {
      val endpoint = new RemoteEndpoint(ui) { override private[remote] def waitsFor = 50.millis }
      val session  = new TestSession
      endpoint.opened(session)
      (endpoint, session)
    }
    val (_, silent)        = connect()
    val (pinging, pings)   = connect()
    val (asking, asks)     = connect()
    pinging.message("""{"ping":1}""", pings)
    asking.message("""{"open":"/"}""", asks)
    for {
      _ <- until(!silent.isOpen && !pings.isOpen)
    } yield assert(silent.closed.exists(_.code == CloseCodes.TryAgainLater) && asks.isOpen)
  }

  test("a text is a field's, and one that the page has locked meanwhile goes on from there when it is open again") {
    var note: IslandInput = null
    for {
      browser <- open(RemoteSettings.default.withLongestText(5000)) { note = islandInput("a-note", "note", standalone = true) {}; text("not a field") {} }
      shown    = browser.mirror.find("a-note").head
      // What no browser tells is not kept either: it would be too much.
      _        = values(browser, browser.mirror.find("body").head, s"\"${"x" * 6000}\"")
      _        = values(browser, browser.mirror.find("body").head, "6000,0,\"x\"")
      _        = values(browser, shown, s"\"${"a" * 2000}\"")
      _        = note.environment.dispatcher.turn(note.editableProperty.set(false))
      _       <- until(browser.read().mirror.find("a-note").head.properties("readOnly") == true)
      _        = values(browser, shown, "2000,0,\"b\"")
      _        = assert(note.value.get == "a" * 2000)
      _        = note.environment.dispatcher.turn(note.editableProperty.set(true))
      _       <- until(browser.read().mirror.find("a-note").head.properties("readOnly") != true)
      _        = values(browser, shown, "2001,0,\"c\"")
    } yield assert(note.value.get == "a" * 2000 + "bc" && browser.session.isOpen)
  }

  test("the long texts of all pages have a limit, but for what each page has room for by itself") {
    val ui = new RemoteUi(_ => new Document({ val _ = islandInput("a-note", "note", standalone = true) {} }), RemoteSettings.default.withLongestText(200_000).withMostText(400_000))
    def tell(browser: TestBrowser, length: Int): Unit = values(browser, browser.mirror.find("a-note").head, s"\"${"x" * length}\"")
    val browsers = Vector.fill(5)(new TestBrowser(ui))
    for {
      _ <- until(browsers.forall(_.read().trees > 0))
      _  = browsers.take(3).foreach(tell(_, 190_000))
      _  = assert(browsers.forall(_.session.isOpen))
      // There is no room for a fourth, nor for a long message on its way, but for a usual text.
      _  = tell(browsers(3), 190_000)
      _  = assert(browsers(3).session.closed.exists(_.code == CloseCodes.TryAgainLater) && ui.size == 4)
      _  = tell(browsers(4), 60_000)
      _  = (1 to 4).foreach(_ => browsers(4).tell("+" + "x" * 16_000))
      _  = assert(browsers(4).session.isOpen)
      _  = (1 to 4).foreach(_ => if (browsers(4).session.isOpen) browsers(4).tell("+" + "x" * 16_000))
      _  = assert(browsers(4).session.closed.exists(_.code == CloseCodes.TryAgainLater))
      _  = browsers(4).endpoint.closed()
      // Who leaves, or makes a text shorter, makes room.
      _  = browsers(0).tell("""{"leave":1}""")
      _  = tell(browsers(1), 2000)
      next = Vector.fill(2)(new TestBrowser(ui))
      _ <- until(next.forall(_.read().trees > 0))
      _  = next.foreach(tell(_, 190_000))
    } yield assert(next.forall(_.session.isOpen))
  }

  test("no page is kept at an address that is longer than any") {
    val ui      = new RemoteUi(_ => new Document(text("page") {}))
    val browser = new TestBrowser(ui, url = "/" + "x" * 20_000)
    assert(browser.session.closed.exists(_.code == CloseCodes.TryAgainLater) && ui.size == 0)
  }
}
