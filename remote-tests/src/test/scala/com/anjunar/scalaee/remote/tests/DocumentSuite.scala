package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.remote.internal.ContentPolicy
import com.anjunar.scalaee.remote.testkit.RemoteTestKit
import com.anjunar.scalaee.remote.{Remote, RemoteSettings, Waking}
import com.anjunar.scalaee.ui.browser.Rendering
import munit.FunSuite

import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Base64
import scala.concurrent.duration.*

/** The pages as HTML, as who asks for an address gets them first (docs/ARCHITECTURE.md 4.5). */
class DocumentSuite extends FunSuite {
  private var server: TestServer = null.asInstanceOf[TestServer]

  override def beforeAll(): Unit = server = new TestServer(0, _.setDocumentWithin(1.second), _.setHtmlFirst(false))
  override def afterAll(): Unit  = server.stop()

  private def get(path: String, headers: (String, String)*): HttpResponse[String] = new Visitor(server.address).get(path, headers*)

  private def contains(html: String, part: String): Unit = assert(html.contains(part), s"'$part' is not in $html")

  test("a page is in its document, in the browser's language, and is over with it") {
    val before = server.living
    val html   = get("/open/desk?day=today", "Accept-Language" -> "de").body
    contains(html, """<html lang="de">""")
    contains(html, "<p id=\"about\">/open/desk?day=today de  0x0 nobody</p>")
    contains(html, """<button id="add" type="button" data-remote-on="click">add</button>""")
    // Nobody could send it yet, and the browser is not to load the page with it.
    contains(html, """<form id="form" method="dialog" data-remote-on="submit">""")
    contains(html, "<noscript>")
    assertEquals(server.living, before)
    assertEquals(server.forAll.size, 0)
  }

  test("what a field holds is in the document") {
    val html = get("/open/served").body
    assert("""<input[^>]*id="marked"[^>]* checked""".r.findFirstIn(html).nonEmpty && """<input[^>]*id="checked"[^>]* checked""".r.findFirstIn(html).isEmpty, html)
    assert("""<input[^>]*id="first"[^>]* value="As it was"""".r.findFirstIn(html).nonEmpty, html)
    assertEquals("""<option[^>]* selected""".r.findAllIn(html).size, 2, html)
    contains(html, """<option value="green" selected>Green</option>""")
    contains(html, "one <!---->written <b>&lt;three&gt;</b> &amp; four")
    assert(!html.contains("Only the page has it") && html.contains("Only the document has it"), html)
  }

  test("an element's own styles are in a style sheet, which the policy allows by its digest") {
    val document = get("/open/served")
    val sheet    = "<style>(.*?)</style>".r.findFirstMatchIn(document.body).get.group(1)
    contains(sheet, "max-width:250px;display:inline-block")
    val digest = Base64.getEncoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(sheet.getBytes(UTF_8)))
    contains(document.headers.firstValue("Content-Security-Policy").get, s"style-src 'self' 'sha256-$digest';")
    assert(!document.body.contains(" style="))
  }

  test("the head has what the page wants there") {
    val html = get("/open/titled").body
    contains(html, "<title>Served &lt;written&gt;</title>")
    contains(html, """name="description"""")
    contains(html, """content="One &amp; &quot;two&quot;"""")
    contains(html, """&quot;title&quot;:&quot;Open&quot;""") // for when the page has none any more
    contains(get("/open/served").body, "<title>Open</title>")
  }

  test("an island's element is there with what the page gives it, and its program is in the head") {
    val html = get("/open/island?key=document").body
    val note = "<test-note[^>]*>".r.findFirstIn(html).get
    contains(note, "data-remote-properties=\"{&quot;")
    contains(note, "&quot;tone&quot;:&quot;calm&quot;")
    contains(note, "&quot;value&quot;:&quot;Hello&quot;")
    contains(note, "shouted")
    assert("""<script[^>]*note[^>]*type="module"|<script[^>]*type="module"[^>]*note""".r.findFirstIn(html).nonEmpty, html)
    // The player sees to the properties, and comes first.
    assert(html.indexOf("/player-") < html.indexOf("type=\"module\""), html)
  }

  test("a route says its status, and a page can say another") {
    for ((path, status) <- Seq("/open" -> 200, "/open/routes/row/7" -> 200, "/open/routes/nowhere" -> 404, "/open/served?status=410" -> 410, "/open/served?status=403" -> 403))
      assertEquals(get(path).statusCode, status, path)
    contains(get("/open/served?status=410").body, "Only the document has it")
    // Whoever has scripts goes on with the page anyway.
    contains(get("/open/routes/nowhere").body, "data-remote=")
  }

  test("a page that cannot be built is an error, and says so to the browser that opens it as well") {
    var document = null.asInstanceOf[HttpResponse[String]]
    val logged   = Logs.during { document = get("/open/served?fail=yes") }
    assertEquals(document.statusCode, 500)
    contains(document.body, "data-remote=")
    assert(!document.body.contains("data-remote-served") && logged.exists(_.contains("writing the page")), s"$logged ${document.body}")
  }

  test("a document waits for what its page loads, but not for ever") {
    for (page <- Seq("loading", "fetching")) {
      val document = get(s"/open/$page?millis=200")
      assertEquals(document.statusCode, 200)
      contains(document.body, ">Found<")
    }
    val late = get("/open/fetching?millis=2500")
    assertEquals(late.statusCode, 503)
    assertEquals(late.headers.firstValue("Retry-After").get, "60")
    assert(late.body.contains(">Fetching<") && !late.body.contains("Found"), late.body)
  }

  test("an application can do without") {
    val visitor = new Visitor(server.address)
    val _       = visitor.get("/login?user=ada")
    val html    = visitor.get("/").body
    assert(html.contains("data-remote=") && html.contains("<noscript>") && !html.contains("data-remote-served") && !html.contains("id=\"add\""), html)
    assert(!html.contains("&quot;length&quot;"), html)
  }

  test("a browser that shows the document gets the page when it has loaded") {
    val visitor = new Visitor(server.address)
    val start   = visitor.start("/open/loading?millis=300")
    val length  = """"length":(\d+)""".r.findFirstMatchIn(start.json).get.group(1)
    val first   = visitor.open("/open/loading?millis=300", start, "served" -> length).expect("[")
    assert(first.startsWith("[1,") && first.contains("Found") && !first.contains("Nothing yet"), first)
    // Whoever shows nothing yet gets what there is.
    val other = visitor.open("/open/loading?millis=300").expect("[")
    assert(other.contains("Nothing yet"), other)
  }

  // --- when it comes alive ----------------------------------------------------------------------------------------------

  private def wake(document: HttpResponse[String]): String = """&quot;wake&quot;:&quot;(\w+)""".r.findFirstMatchIn(document.body).fold("")(_.group(1))

  test("a page waits for its user in the document, without a ticket, and a crawler's for nobody") {
    val document = get("/asleep/desk")
    assertEquals(wake(document), "sign")
    assert(!document.body.contains("ticket"), document.body)
    assertEquals(wake(get("/asleep/desk", "User-Agent" -> "Mozilla/5.0 (compatible; Googlebot/2.1)")), "never")
    assertEquals(wake(get("/asleep/desk?wake=touch")), "touch")
    val visitor = new Visitor(server.address)
    val _       = visitor.get("/login?user=ada")
    val hers    = visitor.get("/shop")
    assertEquals(wake(hers), "")
    contains(hers.body, "&quot;ticket&quot;")
  }

  test("a page that has to go on without its user begins without them") {
    val document = get("/asleep/kept")
    assertEquals(wake(document), "")
    contains(document.body, "&quot;ticket&quot;")
  }

  test("a cache may keep what is nobody's") {
    val document = get("/asleep/desk")
    assertEquals(document.headers.firstValue("Cache-Control").get, "public, max-age=60")
    contains(document.headers.firstValue("Vary").get, "Cookie")
    val visitor = new Visitor(server.address)
    val _       = visitor.get("/login?user=ada")
    for (other <- Seq(get("/asleep/kept"), get("/asleep/routes/nowhere"), get("/asleep/desk", "User-Agent" -> "a bot"), visitor.get("/asleep/desk"), get("/full/desk")))
      assertEquals(other.headers.firstValue("Cache-Control").get, "private, no-cache", s"${other.uri}")
  }

  test("the more pages there are, the more they want to be asked, and one too many reads on") {
    val crowd = new TestServer(0, _.setWaking(Waking.byVisitor).setMaxPages(5))
    try {
      val visitor = new Visitor(crowd.address)
      def open(): Visitor#Line = visitor.open("/open", Visitor.read(visitor.get("/_remote/open/start").body))
      val lines = (1 to 4).map { number =>
        assertEquals(wake(visitor.get("/open")), "sign", s"$number")
        open()
      }
      assertEquals(wake(visitor.get("/open")), "touch")
      val last = open()
      assertEquals(wake(visitor.get("/open/kept")), "touch")
      val start = Visitor.read(visitor.get("/_remote/open/start").body)
      val more  = visitor.connect(start.socket)
      more.hello(start.ticket, "/open")
      assertEquals(more.reason(), "busy")
      (last +: lines).foreach(_.say("bye"))
    } finally crowd.stop()
  }

  test("the page of somebody who is not signed in is parked earlier") {
    val visitor = new Visitor(server.address)
    val line    = visitor.open("/asleep/desk", Visitor.read(visitor.get("/_remote/asleep/start").body))
    line.expectBatch("add")
    assertEquals(line.reason(), "parked")
  }

  test("a test sees the document of the page it opens") {
    val page = RemoteTestKit.open(RemoteSettings().setAnonymous(true)) { _ =>
      new TestPages.Tag("main")({
        Remote.status(410)
        TestPages.tag("p", "live") { com.anjunar.scalaee.ui.html.TextComponent.text(s"${Rendering.isLive}") {} }
      })
    }
    try {
      assertEquals(page.document.get.status, 410)
      contains(page.document.get.text, "<p id=\"live\">false</p>")
      assertEquals(page.one("#live").text, "true")
    } finally page.close()
  }

  test("a policy gets the digest where it says something about styles, and no other") {
    val digest = s"'sha256-${Base64.getEncoder.encodeToString(MessageDigest.getInstance("SHA-256").digest("a{}".getBytes(UTF_8)))}'"
    for ((policy, expected) <- Seq(
        "default-src 'self'; style-src 'self'; object-src 'none'" -> s"default-src 'self'; style-src 'self' $digest; object-src 'none'",
        "default-src 'none'; Style-Src 'none'"                    -> s"default-src 'none'; Style-Src $digest",
        "default-src 'self' data:"                                -> s"default-src 'self' data:; style-src 'self' data: $digest",
        "style-src 'self' 'unsafe-inline'"                        -> "style-src 'self' 'unsafe-inline'",
        "style-src 'nonce-1' 'unsafe-inline'"                     -> s"style-src 'nonce-1' 'unsafe-inline' $digest",
        "style-src 'self'; style-src-elem https://a.example"      -> s"style-src 'self'; style-src-elem https://a.example $digest",
        "script-src 'self'"                                       -> "script-src 'self'"
      )) assertEquals(ContentPolicy.withStyle(policy, "a{}"), expected)
  }

  test("a document is written in a few milliseconds") {
    def median(path: String): Double = {
      val visitor = new Visitor(server.address)
      (1 to 300).foreach(_ => visitor.get(path))
      val times = (1 to 200).map { _ => val from = System.nanoTime; assertEquals(visitor.get(path).statusCode, 200); (System.nanoTime - from) / 1e6 }.sorted
      println(f"$path: median ${times(100)}%.1f ms, 95 %% ${times(190)}%.1f ms, over HTTP")
      times(100)
    }
    for (path <- Seq("/open", "/open/tables")) assert(median(path) < 100)
  }
}
