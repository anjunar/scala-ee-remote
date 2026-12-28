package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.{ServletContext, UserPrincipal}
import com.anjunar.scalaee.servlet.http.HttpSession
import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent, UiEnvironment}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.Button.button
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.EventDsl.onClick
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.remote.testkit.Mirror
import com.anjunar.scalaee.websocket.{HandshakeRequest, HandshakeResponse, ServerEndpointConfig}
import org.scalatest.funsuite.AsyncFunSuite

import scala.collection.mutable
import scala.concurrent.duration.DurationInt
import scala.concurrent.{ExecutionContext, Future}

/** Whose a page is, how it ends with the caller's session, and what surrounds it (16.9). */
class RemoteCallerSpec extends AsyncFunSuite {
  import TestBrowser.until

  override implicit def executionContext: ExecutionContext = ExecutionContext.global

  /** A session that ends when it is told to. */
  private final class MemorySession(seconds: Int = 1800) extends HttpSession {
    @volatile private var isOver                          = false
    private def open[A](answer: => A): A                  = if (isOver) throw new IllegalStateException("the session has ended") else answer
    val id: String                                        = "one"
    def creationTime: Long                                = open(0L)
    def lastAccessedTime: Long                            = open(0L)
    def servletContext: ServletContext                    = throw new UnsupportedOperationException
    def maxInactiveInterval: Int                          = seconds
    def maxInactiveInterval_=(seconds: Int): Unit         = ()
    def getAttribute(name: String): Option[Any]           = open(None)
    def attributeNames: Seq[String]                       = open(Nil)
    def setAttribute(name: String, value: Any): Unit      = open(())
    def removeAttribute(name: String): Unit               = open(())
    def invalidate(): Unit                                = open { isOver = true }
    def isNew: Boolean                                    = open(false)
  }

  private final class Block(body: AbstractComponent ?=> Unit) extends AbstractCustomComponent {
    override def compose(): Unit = DslLayer.render(this)(body(using this))
  }
  private def page(settings: RemoteSettings = RemoteSettings.default)(body: RemoteVisit => AbstractComponent ?=> Unit): RemoteUi =
    new RemoteUi(visit => new Block(body(visit)), settings)

  private def shown(browsers: TestBrowser*): Future[Unit] = until { browsers.forall(_.read().trees > 0) }
  private def code(browser: TestBrowser): Int             = browser.session.closed.fold(0)(_.code.code)

  test("the handshake says who asks, and the page knows it") {
    val session = new MemorySession
    val request = new HandshakeRequest {
      def headers: Map[String, Seq[String]]    = Map.empty
      def header(name: String): Option[String] = None
      def httpSession: Option[HttpSession]     = Some(session)
      def userPrincipal: Option[UserPrincipal] = Some(UserPrincipal("ada"))
      def requestUri: String                   = "/ui"
      def queryString: Option[String]          = None
    }
    val config = new ServerEndpointConfig {
      def path: String                                = "/ui"
      def endpointClass: ClassDescriptor[?]           = throw new UnsupportedOperationException
      val userProperties: mutable.Map[String, Any]    = mutable.Map.empty
    }
    val response = new HandshakeResponse {
      def setHeader(name: String, value: String): Unit = ()
      def addHeader(name: String, value: String): Unit = ()
    }
    new RemoteHandshake().modifyHandshake(config, request, response)
    assert(!config.userProperties.contains(RemoteCaller.AddressKey))
    new RemoteHandshake { override protected def address(request: HandshakeRequest): Option[String] = Some("192.0.2.1") }
      .modifyHandshake(config, request, response)

    var asked: Any = null
    val ui         = page()(visit => { asked = visit.caller; div() })
    val here       = new TestSession
    here.userProperties ++= config.userProperties
    final class Asked extends RemoteEndpoint(ui) { def from: Option[String] = address(here) }
    val endpoint   = new Asked
    endpoint.message("""{"open":"/"}""", here)
    until(here.size > 0).map { _ =>
      assert(asked == RemoteCaller(Some(session), Some("ada")))
      assert(endpoint.from.contains("192.0.2.1"))
    }
  }

  test("a user who signs out ends all pages of the session for good, and no others") {
    val mine   = new MemorySession
    val others = new MemorySession
    val ui     = page() { visit =>
      button("out")(onClick(_ => visit.caller.asInstanceOf[RemoteCaller].session.foreach(_.invalidate())))
    }
    val here    = new TestBrowser(ui, who = RemoteCaller(Some(mine), Some("ada")))
    val beside  = new TestBrowser(ui, who = RemoteCaller(Some(mine), Some("ada")))
    val another = new TestBrowser(ui, who = RemoteCaller(Some(others), Some("ada")))
    for {
      _ <- shown(here, beside, another)
      _  = here.click(here.mirror.find("button").head)
      _  = assert(code(here) == 1008)
      // The page beside it is found by the next look at all pages, or by the container, which closes its connection.
      _ <- until(code(beside) == 1008)
      _  = beside.comeBack()
    } yield {
      assert(another.session.isOpen)
      assert(!beside.session.isOpen)
      assert(ui.size == 1)
    }
  }

  test("another user in the same session ends the pages of the one before") {
    val session = new MemorySession
    val ui      = page()(_ => div())
    val before  = new TestBrowser(ui, who = RemoteCaller(Some(session), Some("ada")))
    val same    = new TestBrowser(ui, who = RemoteCaller(Some(session), Some("ada")))
    for {
      _ <- shown(before, same)
      next = new TestBrowser(ui, who = RemoteCaller(Some(session), Some("grace")))
      _ <- shown(next)
      _ <- until(code(before) == 1008 && code(same) == 1008)
    } yield {
      assert(next.session.isOpen)
      assert(ui.size == 1)
    }
  }

  test("the pages of a user who is locked out end, whatever connection they have") {
    val ui   = page()(_ => div())
    val ada  = new TestBrowser(ui, who = RemoteCaller(None, Some("ada")))
    val lost = new TestBrowser(ui, who = RemoteCaller(None, Some("ada")))
    val not  = new TestBrowser(ui, who = RemoteCaller(None, Some("grace")))
    for {
      _ <- shown(ada, lost, not)
      _  = lost.lose()
      _  = ui.end { case known: RemoteCaller => known.user.contains("ada"); case _ => false }
      _ <- until(ui.size == 1)
    } yield {
      assert(code(ada) == 1008)
      assert(not.session.isOpen)
    }
  }

  test("nobody has more pages than one may have: who is signed in is counted, and else the address") {
    val ui                                          = page(RemoteSettings.default.withMaxPagesEach(2))(_ => div())
    def visitor(from: String)                       = new TestBrowser(ui, who = RemoteCaller(Some(new MemorySession), None), from = Some(from))
    def member(name: String, from: String)          = new TestBrowser(ui, who = RemoteCaller(Some(new MemorySession), Some(name)), from = Some(from))
    val visitors                                    = Seq(visitor("192.0.2.1"), visitor("192.0.2.1"))
    val members                                     = Seq(member("ada", "192.0.2.1"), member("ada", "198.51.100.7"), member("grace", "192.0.2.1"))
    val unknown                                     = Seq.fill(3)(new TestBrowser(ui))
    for {
      _      <- shown(visitors ++ members ++ unknown*)
      third   = visitor("192.0.2.1")
      _       = assert(code(third) == 1013 && !third.session.isOpen)
      _       = assert(code(member("ada", "203.0.113.9")) == 1013)
      other   = visitor("198.51.100.7")
      _      <- shown(other)
      // A page counts until it ends, and not its connection, which may come from somewhere else by now.
      _       = visitors.head.lose()
      _       = assert(code(visitor("192.0.2.1")) == 1013)
      _       = visitors.head.comeBack(from = Some("203.0.113.9"))
      _       = assert(visitors.head.read().session.isOpen)
      _       = assert(code(visitor("192.0.2.1")) == 1013)
      _       = visitors.head.tell("""{"leave":1}""")
      _      <- until(ui.size == 8)
      next    = visitor("192.0.2.1")
      _      <- shown(next)
    } yield assert(code(visitor("192.0.2.1")) == 1013)
  }

  test("an application says itself for whom a page counts, and a page that cannot be made counts for nobody") {
    var isBroken = true
    val settings = RemoteSettings.default.withMaxPagesEach(1, (caller, _) => Some(caller).filter(_ != "robot"))
      .withScope((_, _) => if (isBroken) throw new IllegalStateException("no scope") else RemoteScope.none)
    val ui       = page(settings)(_ => div())
    intercept[IllegalStateException](new TestBrowser(ui, who = "ada"))
    isBroken = false
    val pages    = Seq("ada", "robot", "robot").map(who => new TestBrowser(ui, who = who))
    shown(pages*).map(_ => assert(code(new TestBrowser(ui, who = "ada")) == 1013 && ui.size == 3))
  }

  test("an address of IPv6 is that of its network") {
    val ones = Seq("2001:db8:1:2:3:4:5:6", "2001:0db8:0001:0002::1", "[2001:DB8:1:2::9]", "2001:db8:1:2:ffff::%eth0")
    assert(ones.map(RemoteSettings.networkOf).distinct == Seq("2001:db8:1:2"))
    assert(RemoteSettings.networkOf("2001:db8::1") == "2001:db8:0:0")
    assert(RemoteSettings.networkOf("::ffff:192.0.2.1") == "192.0.2.1")
    assert(RemoteSettings.networkOf("192.0.2.1") == "192.0.2.1")
    assert(RemoteSettings.networkOf("192.0.2.1:4711") == "192.0.2.1")
    assert(RemoteSettings.networkOf("[2001:db8:1:2::9]:4711") == "2001:db8:1:2")
    assert(RemoteSettings.networkOf("::1") == RemoteSettings.networkOf("0:0:0:0:0:0:0:1"))
    assert(RemoteSettings.networkOf("::1") != RemoteSettings.networkOf("::2"))
    // What no address is counts for itself.
    assert(Seq("unknown", "", "::", "1::2::3", "a:b").map(RemoteSettings.networkOf).distinct.size == 5)
  }

  test("the browser hears how often it has to come anew, so that its session lives on") {
    val ui      = page()(_ => div())
    val short   = new TestBrowser(ui, who = RemoteCaller(Some(new MemorySession(60)), None))
    val long    = new TestBrowser(ui, who = RemoteCaller(Some(new MemorySession(86400)), None))
    val endless = new TestBrowser(ui, who = RemoteCaller(Some(new MemorySession(0)), None))
    val none    = new TestBrowser(ui)
    shown(short, long, endless, none).map { _ =>
      def told(browser: TestBrowser) = Mirror.parse(browser.texts.head).get("renew")
      assert(told(short).contains(20000))
      assert(told(long).contains(300000))
      assert(told(endless).isEmpty && told(none).isEmpty)
    }
  }

  test("a page has its scope from before it is made until all of it is gone") {
    val log = mutable.ArrayBuffer.empty[String]
    final class Known extends RemoteScope {
      override def environment(base: UiEnvironment): UiEnvironment = { log += "environment"; base }
      override def provide(root: AbstractComponent): Unit          = log += s"provide ${root.isDisposed}"
      override def close(): Unit                                   = log += "close"
    }
    val settings = RemoteSettings.default.withScope { (url, session) => log += s"scope $url ${session.isOpen}"; new Known }
    var ends     = () => ()
    lazy val ui: RemoteUi = page(settings) { _ =>
      log += "page"
      summon[AbstractComponent].own(com.anjunar.scalaee.property.Subscription.onClose(log += "disposed"))
      button("end")(onClick { _ => ends(); log += "handler done" })
      div(text("here") {})
    }
    val browser = new TestBrowser(ui, "/start")
    for {
      _ <- shown(browser)
      _  = assert(log.toSeq == Seq("scope /start true", "environment", "provide false", "page"))
      _  = ends = () => ui.close()
      _  = log.clear()
      _  = browser.click(browser.mirror.find("button").head)
      _ <- until(log.contains("close"))
      _  = ui.close()
    } yield assert(log.toSeq == Seq("disposed", "handler done", "close"))
  }

  test("a page that cannot be made closes its scope, and an ended session gets none") {
    var closed   = 0
    val settings = RemoteSettings.default
      .withEnvironment(_ => new UiEnvironment(com.anjunar.scalaee.ui.ssr.UiServer.environment().dispatcher, (_, _) => ()))
      .withScope((_, _) => new RemoteScope { override def close(): Unit = closed += 1 })
    val broken = new TestBrowser(page(settings)(_ => throw new IllegalStateException("no page")))
    val over   = new MemorySession
    over.invalidate()
    val late = new TestBrowser(page(settings)(_ => div()), who = RemoteCaller(Some(over), None))
    until(closed == 1).map { _ =>
      assert(broken.read().trees == 0)
      assert(late.read().trees == 0 && !late.session.isOpen)
      assert(closed == 1)
    }
  }
}
