package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.{ListProperty, Property, Subscription}
import com.anjunar.scalaee.ui.browser.{EventRule, Keys, UiEvent}
import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent, UiEnvironment, UiErrorHandler}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.AttributeDsl.setAttribute
import com.anjunar.scalaee.ui.html.Button.button
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.EventDsl.{on, onClick, onWindow}
import com.anjunar.scalaee.ui.html.Li.li
import com.anjunar.scalaee.ui.html.PropertyDsl.{property, setProperty}
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.Ul.ul
import com.anjunar.scalaee.ui.html.ElementComponent
import com.anjunar.scalaee.ui.ssr.UiServer
import com.anjunar.scalaee.ui.statement.foreach
import org.scalatest.funsuite.AsyncFunSuite

import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.DurationInt
import scala.concurrent.{ExecutionContext, Future, Promise}

/** A page and its browser (16.3 to 16.6): events, values, losses and limits, over a connection in memory. */
class RemotePageSpec extends AsyncFunSuite {
  import TestBrowser.until

  override implicit def executionContext: ExecutionContext = ExecutionContext.global

  private final class Block(body: AbstractComponent ?=> Unit) extends AbstractCustomComponent {
    override def compose(): Unit = DslLayer.render(this)(body(using this))
  }

  private final class Field(name: String)(body: Field ?=> Unit) extends ElementComponent {
    val tagName                  = "input"
    override def compose(): Unit = DslLayer.render(this) {
      setAttribute("name", name)
      body(using this)
    }
  }
  private def field(name: String)(body: Field ?=> Unit)(using AbstractComponent): Field = DslLayer.child(new Field(name)(body)) {}

  private def page(body: RemoteVisit => AbstractComponent ?=> Unit, settings: RemoteSettings = RemoteSettings.default): RemoteUi =
    new RemoteUi(visit => new Block(body(visit)), settings)

  private def counter(count: Property[Int]): RemoteVisit => AbstractComponent ?=> Unit = _ => {
    button("add")(onClick(_ => count.set(count.get + 1)))
    div(text(count.map(_.toString)) {})
  }

  private def shown(browser: TestBrowser): Future[Unit] = until { browser.read(); browser.trees > 0 }

  test("a browser gets the page, and its click changes it") {
    val count   = Property(0)
    val ui      = page(counter(count))
    val browser = new TestBrowser(ui, "/start?x=1#here")
    for {
      _ <- shown(browser)
      _ = assert(browser.mirror.find("button").head.listeners == Vector("click"))
      _ = browser.click(browser.mirror.find("button").head)
      _ = browser.read()
    } yield {
      assert(count.get == 1)
      assert(browser.mirror.find("div").head.textContent == "1")
      assert(browser.done == 1)
      assert(browser.texts.last == """{"n":2,"done":1,"do":[["t",5,"1"]]}""")
      assert(ui.size == 1)
    }
  }

  test("the page knows the address that its browser shows") {
    var url     = ""
    val browser = new TestBrowser(page(visit => { url = visit.url; div() }), "/start?x=1#here")
    shown(browser).map(_ => assert(url == "/start?x=1#here"))
  }

  test("a change from outside reaches the browser by itself, several of them as one message") {
    val rows                               = ListProperty[String]("a")
    var environment: UiEnvironment | Null  = null
    val browser = new TestBrowser(page { visit =>
      environment = visit.environment
      ul(foreach(rows)(row => li(text(row) {})))
    })
    for {
      _ <- shown(browser)
      _ = environment.nn.dispatcher.turn {
        rows.add("b")
        rows.add("c")
        rows.remove("a")
      }
      _ <- until { browser.read(); browser.mirror.text == "bc" }
    } yield assert(browser.got == 2)
  }

  test("what is typed is the page's value, and is not said back") {
    val name = Property("")
    val browser = new TestBrowser(page { _ =>
      val typed = field("name") {
        val self = summon[Field]
        on("input")(_ => name.set(property[String]("value").getOrElse("")))
        self.own(name.observe(setProperty("value", _)))
      }
      button("clear")(onClick(_ => name.set("")))
      div(text(name.map(_.toUpperCase)) {})
      val _ = typed
    })
    for {
      _ <- shown(browser)
      input = browser.mirror.find("input").head
      _     = browser.enter(input, "anna")
      _     = browser.read()
      first = browser.texts.last
      _     = browser.click(browser.mirror.find("button").head)
      _     = browser.read()
    } yield {
      assert(first == """{"n":2,"done":1,"do":[["t",6,"ANNA"]]}""")
      assert(input.properties("value") == "")
      assert(name.get == "")
    }
  }

  test("values that nobody listens to come with the next event") {
    var seen = ""
    val browser = new TestBrowser(page { _ =>
      val quiet = field("quiet") {}
      button("ok")(onClick(_ => seen = quiet.property[String]("value").getOrElse("none")))
    })
    for {
      _ <- shown(browser)
      quiet = browser.mirror.numberOf(browser.mirror.find("input").head)
      _     = browser.click(browser.mirror.find("button").head, s""","values":[[$quiet,"there"]]""")
    } yield assert(seen == "there")
  }

  test("an event goes from the inside out, until a handler stops it, and says what was pressed") {
    val order   = new StringBuilder
    var last: UiEvent | Null = null
    val browser = new TestBrowser(page { _ =>
      div {
        on("keydown") { _ => order.append("out ") }
        div {
          on("keydown") { event =>
            order.append("middle ")
            last = event
            if (event.key == "Escape") event.stopPropagation()
          }
          button("b") { on("keydown") { _ => order.append("in ") } }
        }
      }
    })
    for {
      _ <- shown(browser)
      inner = browser.mirror.find("button").head
      _     = browser.event(inner, "keydown", ""","key":"a","shift":1,"x":1.5""")
      _     = browser.event(inner, "keydown", ""","key":"Escape"""")
      _     = browser.event(inner, "keydown", ""","key":"a","alone":1""")
    } yield {
      assert(order.toString == "in middle out in middle in ")
      assert(last.nn.key == "Escape" && !last.nn.shift && last.nn.button == -1)
    }
  }

  test("each listener gets what its rule lets through, with what the browser alone knows, and the window's come last") {
    val order   = new StringBuilder
    val browser = new TestBrowser(page { _ =>
      div {
        on("keydown", Keys("a", "b").plain) { event => order.append(s"out-${event.key} ") }
        on("click", EventRule.any.onlySelf) { _ => order.append("self ") }
        on("click", EventRule.any.ignoreInside("button")) { _ => order.append("beside ") }
        onWindow("click", EventRule.any.ignoreInside("p")) { event => order.append(s"window-${event.button} ") }
        button("b") {
          on("keydown", Keys("b").prevent) { event => order.append(s"in-${event.isPrevented} ") }
          on("click", EventRule.any.oneAtATime) { _ => order.append("pay ") }
        }
      }
    })
    for {
      _ <- shown(browser)
      outer = browser.mirror.find("div").head
      inner = browser.mirror.find("button").head
      _     = browser.event(inner, "keydown", ""","key":"a"""")
      _     = browser.event(inner, "keydown", ""","key":"b"""")
      _     = browser.event(inner, "keydown", ""","key":"a","ctrl":1""")
      keys  = order.toString
      _     = order.clear()
      _     = browser.click(outer, ""","button":0""")
      _     = browser.click(inner, s""","button":0,"not":[[${browser.mirror.numberOf(outer)},"button"]]""")
      _     = browser.click(inner, s""","button":0,"not":[[${browser.mirror.numberOf(outer)},"button"],[${browser.mirror.numberOf(inner)},""],[-${browser.mirror.numberOf(outer)},"p"]]""")
      _     = browser.say(""""type":"click","alone":1""")
    } yield {
      assert(keys == "out-a in-true ")
      assert(order.toString == "self beside window-0 pay window-0 window--1 ")
    }
  }

  test("what a browser keeps its user from is not done for one that says otherwise") {
    var clicks = 0
    var typed  = ""
    val browser = new TestBrowser(page { _ =>
      button("off") { setProperty("disabled", true); onClick(_ => clicks += 1) }
      DslLayer.child(new ElementComponent {
        val tagName                  = "fieldset"
        override def compose(): Unit = DslLayer.render(this) {
          setAttribute("disabled", "")
          button("in")(onClick(_ => clicks += 1))
        }
      }) {}
      val fixed = field("fixed") { setProperty("value", "mine"); setProperty("readOnly", true) }
      button("on")(onClick { _ => clicks += 100; typed = fixed.property[String]("value").get })
    })
    for {
      _ <- shown(browser)
      buttons = browser.mirror.find("button")
      _       = buttons.take(2).foreach(browser.click(_))
      _       = browser.say(""""on":999,"type":"click"""")
      _       = browser.say(""""on":1,"type":"click"""")
      _       = browser.event(buttons.last, "nothing")
      fixed   = browser.mirror.numberOf(browser.mirror.find("input").head)
      _       = browser.click(buttons.last, s""","values":[[$fixed,"yours"],[999,"x"],["a"],7]""")
      _       = browser.read()
    } yield {
      assert(clicks == 100)
      assert(typed == "mine")
      assert(browser.done == 6)
    }
  }

  test("a select takes what one of its options says") {
    var chosen = Seq.empty[Any]
    def tag(name: String)(body: ElementComponent ?=> Unit)(using AbstractComponent): Unit =
      DslLayer.child(new ElementComponent { val tagName = name; override def compose(): Unit = DslLayer.render(this)(body(using this)) }) {}: Unit
    val browser = new TestBrowser(page { _ =>
      tag("select") {
        tag("option") { setAttribute("value", "a"); text("One") {} }
        tag("option")(text(" Two  words ") {})
        tag("option") { setAttribute("value", "c"); setAttribute("disabled", "") }
        tag("optgroup") {
          setAttribute("disabled", "")
          tag("option")(setAttribute("value", "d"))
        }
        on("change")(_ => chosen :+= property[Any]("value").getOrElse("none"))
      }
    })
    for {
      _      <- shown(browser)
      select  = browser.mirror.find("select").head
      _       = Seq("z", "", "c", "d", "a", "One", "Two words", "nothing").foreach(browser.enter(select, _, "change"))
      _       = browser.read()
    } yield assert(chosen == Seq("none", "none", "none", "none", "a", "a", "Two words", "Two words"))
  }

  test("a message that is none ends the connection") {
    Seq("nonsense", "[1]", """{"what":1}""", """{"open":"/"}""").map { text =>
      val browser = new TestBrowser(page(_ => div()))
      shown(browser).map { _ =>
        browser.tell(text)
        assert(browser.session.closed.map(_.code.code).contains(1002))
      }
    }.reduce((a, b) => a.flatMap(_ => b))
  }

  test("a failing handler is the page's error, and the page goes on") {
    val errors  = new AtomicInteger
    val handler = new UiErrorHandler { def handle(error: Throwable, where: String): Unit = { val _ = errors.incrementAndGet() } }
    var clicks  = 0
    val settings = RemoteSettings.default.withEnvironment(_ => new UiEnvironment(UiServer.environment().dispatcher, handler))
    val browser = new TestBrowser(page(
      _ => {
        button("bad")(onClick(_ => throw new IllegalStateException("no")))
        button("good")(onClick(_ => clicks += 1))
      },
      settings
    ))
    for {
      _ <- shown(browser)
      _ = browser.mirror.find("button").foreach(browser.click(_))
      _ = browser.read()
    } yield {
      assert(errors.get == 1)
      assert(clicks == 1)
      assert(browser.done == 2)
    }
  }

  test("what is done later is outside of the handler's batch, and what the handler did is shown before") {
    val errors   = new AtomicInteger
    val handler  = new UiErrorHandler { def handle(error: Throwable, where: String): Unit = { val _ = errors.incrementAndGet() } }
    val settings = RemoteSettings.default.withEnvironment(_ => new UiEnvironment(UiServer.environment().dispatcher, handler))
    var inBatch  = Vector.empty[Boolean]
    val state    = Property("idle")
    val browser  = new TestBrowser(page(
      _ => {
        button("save") {
          onClick { _ =>
            inBatch :+= Property.inPropagation
            state.set("saving")
            RemoteUi.later {
              inBatch :+= Property.inPropagation
              state.set("saved")
              throw new IllegalStateException("after all")
            }
          }
        }
        div(text(state) {})
      },
      settings
    ))
    for {
      _ <- shown(browser)
      _ = browser.click(browser.mirror.find("button").head)
      _ <- until { browser.read(); browser.mirror.find("div").head.textContent == "saved" }
    } yield {
      assert(browser.texts.exists(_.contains("\"saving\"")))
      assert(inBatch == Vector(true, false))
      assert(errors.get == 1)
    }
  }

  // ------------------------------------------------------------------------------------------------------- loading

  private final class Loading(answer: Future[String], environment: UiEnvironment) extends AbstractCustomComponent {
    private val value            = Property("...")
    override def compose(): Unit = DslLayer.render(this) {
      environment.run("test")(())
      com.anjunar.scalaee.ui.browser.Rendering.asyncContext(using this).foreach { loading =>
        loading.add(answer.map(value.set)(using environment.executionContext))
      }
      div(text(value) {})
    }
  }

  test("a page is shown once its data is there") {
    val answer  = Promise[String]()
    val browser = new TestBrowser(new RemoteUi(visit => new Loading(answer.future, visit.environment)))
    browser.read()
    assert(browser.trees == 0)
    answer.success("data")
    shown(browser).map(_ => assert(browser.mirror.text == "data"))
  }

  test("a page that loads for too long is shown as it is, and follows its data") {
    val answer   = Promise[String]()
    val settings = RemoteSettings.default.withLoadFor(20.millis)
    val browser  = new TestBrowser(new RemoteUi(visit => new Loading(answer.future, visit.environment), settings))
    for {
      _ <- shown(browser)
      _ = assert(browser.mirror.text == "...")
      _ = answer.success("late")
      _ <- until { browser.read(); browser.mirror.text == "late" }
    } yield assert(browser.trees == 1)
  }

  test("a page that cannot be made says so, and is not kept") {
    val settings = RemoteSettings.default.withEnvironment(_ => new UiEnvironment(UiServer.environment().dispatcher, (_, _) => ()))
    val ui       = page(_ => throw new IllegalStateException("no page"), settings)
    val browser  = new TestBrowser(ui)
    browser.read()
    assert(browser.texts.toSeq == Seq("""{"failed":true}"""))
    assert(!browser.session.isOpen)
    assert(ui.size == 0)
  }

  // -------------------------------------------------------------------------------------------------------- losses

  test("a browser that comes back finds its page, what it missed, and does nothing twice") {
    val count   = Property(0)
    val ui      = page(counter(count))
    val browser = new TestBrowser(ui)
    for {
      _ <- shown(browser)
      add = browser.mirror.find("button").head
      _   = browser.click(add)
      _   = browser.read()
      // This one arrives, but its answer is lost.
      _   = browser.click(add)
      _   = browser.lose()
      // And these happen without a connection.
      _   = browser.click(add)
      _   = browser.click(add)
      _   = assert(count.get == 2)
      _   = browser.comeBack()
      _   = browser.read()
    } yield {
      assert(count.get == 4)
      assert(browser.mirror.find("div").head.textContent == "4")
      assert(browser.trees == 1)
      assert(browser.undone.isEmpty)
      assert(ui.size == 1)
    }
  }

  test("an event that comes before one that was lost is not done, nor is that one forgotten") {
    val count   = Property(0)
    val ui      = page(counter(count))
    val browser = new TestBrowser(ui)
    for {
      _ <- shown(browser)
      add = browser.mirror.find("button").head
      _   = browser.lose()
      _   = browser.click(add)
      _   = browser.comeBack()
      // Told before the page has said what it knows: the first one is missing.
      _   = browser.click(add)
      _   = assert(count.get == 0)
      _   = assert(browser.session.closed.map(_.reasonPhrase).contains("an event is missing"))
      _   = browser.lose()
      _   = browser.comeBack()
      _   = browser.read()
    } yield {
      assert(count.get == 2)
      assert(browser.undone.isEmpty && browser.trees == 1)
    }
  }

  test("a page that changes while nobody looks is up to date for the one who comes back") {
    val count                             = Property(0)
    var environment: UiEnvironment | Null = null
    val browser = new TestBrowser(page { visit => environment = visit.environment; counter(count)(visit) })
    for {
      _ <- shown(browser)
      _ = browser.lose()
      _ = (1 to 50).foreach(i => environment.nn.dispatcher.turn(count.set(i)))
      _ = browser.comeBack()
      _ <- until { browser.read(); browser.mirror.find("div").head.textContent == "50" }
    } yield assert(browser.trees == 1 && browser.got == 2)
  }

  test("the browser may be back before the loss of its old connection is known") {
    val count   = Property(0)
    val browser = new TestBrowser(page(counter(count)))
    for {
      _ <- shown(browser)
      old       = browser.endpoint
      oldsocket = browser.session
      _         = browser.comeBack()
      _         = assert(!oldsocket.isOpen)
      _         = old.closed()
      _         = browser.read()
      _         = browser.click(browser.mirror.find("button").head)
      _         = browser.read()
    } yield {
      assert(browser.trees == 1)
      assert(browser.mirror.find("div").head.textContent == "1")
    }
  }

  test("a page is not given to another caller, nor for another token, nor with a gap") {
    val ui      = page(visit => counter(Property(0))(visit))
    val browser = new TestBrowser(ui, who = "anna")
    for {
      _ <- shown(browser)
      _ = browser.lose()
      _ = browser.comeBack(as = "otto")
      _ <- until { browser.read(); browser.trees == 2 }
      _ = assert(ui.size == 2)
      _ = browser.lose()
      _ = browser.token = "guessed"
      _ = browser.comeBack()
      _ <- until { browser.read(); browser.trees == 3 }
      _ = browser.click(browser.mirror.find("button").head)
      _ = browser.read()
      _ = browser.lose()
      _ = browser.got = 0
      _ = browser.comeBack()
      _ <- until { browser.read(); browser.trees == 4 }
    } yield assert(ui.size == 4)
  }

  test("a page that nobody comes back to ends, and at once if its browser left") {
    val ended = new AtomicInteger
    val ui = page(
      _ => {
        summon[AbstractComponent].own(com.anjunar.scalaee.property.Subscription.onClose { val _ = ended.incrementAndGet() })
        div()
      },
      RemoteSettings.default.withKeepFor(100.millis)
    )
    val first  = new TestBrowser(ui)
    val second = new TestBrowser(ui)
    for {
      _ <- shown(first)
      _ <- shown(second)
      _ = second.tell("""{"leave":1}""")
      _ = second.lose()
      _ = assert(ended.get == 1 && ui.size == 1)
      _ = first.lose()
      _ = assert(ended.get == 1)
      _ <- until(ended.get == 2).recoverWith(_ => until(ended.get == 2))
    } yield assert(ui.size == 0)
  }

  test("a browser that is behind gets fewer messages, and the last state") {
    val count                             = Property(0)
    var environment: UiEnvironment | Null = null
    val browser = new TestBrowser(page { visit => environment = visit.environment; counter(count)(visit) })
    for {
      _ <- shown(browser)
      _ = browser.confirms = false
      _ = (1 to 100).foreach { i =>
        environment.nn.dispatcher.turn(count.set(i))
        environment.nn.dispatcher.turn(())
      }
      // The page's messages come in turns of their own; as many as may be on their way.
      _ <- until(browser.session.size > 0)
      _ <- until { environment.nn.dispatcher.turn(count.set(count.get + 1)); browser.session.size == 8 }
      last = count.get
      _    = assert(browser.session.size == 8)
      _    = browser.confirms = true
      _ <- until { browser.read(); browser.mirror.find("div").head.textContent == count.get.toString }
    } yield assert(browser.got <= 10 && last >= 7)
  }

  // -------------------------------------------------------------------------------------------------------- limits

  test("a page takes so many events, and ends with the one after them") {
    val count   = Property(0)
    val ui      = page(counter(count), RemoteSettings.default.withMostEvents(1))
    val browser = new TestBrowser(ui)
    for {
      _   <- shown(browser)
      add  = browser.mirror.find("button").head
      _    = (1 to 10).foreach(_ => browser.click(add))
      _    = assert(browser.session.isOpen && count.get == 10)
      _    = (1 to 10).foreach(_ => browser.click(add))
    } yield assert(browser.session.closed.map(_.code.code).contains(1013) && count.get < 20 && ui.size == 0)
  }

  test("no more pages live than the settings allow, and none after the end") {
    val ui     = page(visit => counter(Property(0))(visit), RemoteSettings.default.withMaxPages(1))
    val first  = new TestBrowser(ui)
    val second = new TestBrowser(ui)
    for {
      _ <- shown(first)
      _ = assert(second.session.closed.map(_.code.code).contains(1013))
      _ = ui.close()
      _ = assert(!first.session.isOpen && ui.size == 0)
      _ = first.comeBack()
    } yield assert(first.session.closed.map(_.code.code).contains(1013))
  }

  test("a page that nobody uses is parked, unless it is to go on, and another one has what its browser has kept") {
    var going: Subscription | Null = null
    val ui      = page(visit => { counter(Property(0))(visit); button("play")(onClick(_ => going = RemoteUi.keepOpen())) }, RemoteSettings.default.withParking(_ => RemoteParking(60.seconds, 10.seconds)))
    val browser = new TestBrowser(ui)
    for {
      _ <- shown(browser)
      _ = browser.tell("""{"ping":1,"idle":59,"hidden":9}""")
      _ = browser.click(browser.mirror.find("button")(1))
      _ = browser.tell("""{"ping":1,"idle":60}""")
      _ = browser.click(browser.mirror.find("button").head)
      _ = browser.read()
      _ = assert(browser.done == 2 && ui.size == 1)
      _ = going.nn.close()
      _ = going.nn.close()
      _ = browser.tell("""{"ping":1,"idle":0,"hidden":10}""")
      _ <- until(browser.session.closed.map(_.code.code).contains(4001))
      _ = assert(ui.size == 0)
      _ = browser.comeBack()
      _ <- until { browser.read(); browser.trees == 2 }
    } yield assert(ui.size == 1)
  }

  test("how long a page waits for its user is for who they are") {
    val known = RemoteParking.byCaller(RemoteCaller(None, Some("ada")))
    assert(!known.isDue(29 * 60, 299) && known.isDue(30 * 60, 0) && known.isDue(0, 300))
    for (somebody <- Seq(None, RemoteCaller(None, None))) {
      val other = RemoteParking.byCaller(somebody)
      assert(!other.isDue(299, 59) && other.isDue(300, 0) && other.isDue(0, 60))
    }
    assert(!RemoteParking.never.isDue(Int.MaxValue, Int.MaxValue))
  }

  test("the more pages there are, the longer the others wait") {
    val ui = page(visit => counter(Property(0))(visit), RemoteSettings.default.withMaxPages(5))
    assert(ui.waking(isSignedIn = true) == Waking.AtOnce && ui.waking(isSignedIn = false) == Waking.OnSign)
    val browsers = Seq.fill(4)(new TestBrowser(ui))
    assert(ui.waking(isSignedIn = true) == Waking.AtOnce && ui.waking(isSignedIn = false) == Waking.OnTouch)
    val last = new TestBrowser(ui)
    assert(ui.waking(isSignedIn = true) == Waking.OnTouch)
    (browsers :+ last).foreach(_.tell("""{"leave":1}"""))
    assert(ui.waking(isSignedIn = false) == Waking.OnSign)
  }

  test("the document says what its page waits for") {
    def attributes(waking: Waking) = RemoteClient.script("/ui.js", "/ui", waking).attributes.toMap
    assert(!attributes(Waking.AtOnce).contains("data-wake"))
    assert(attributes(Waking.OnSign)("data-wake") == "sign" && attributes(Waking.OnTouch)("data-wake") == "touch")
  }

  test("a ping is answered, before the page is there as well") {
    val browser = new TestBrowser(page(_ => div()))
    browser.tell("""{"ping":1}""")
    until { browser.read(); browser.texts.contains("""{"pong":true}""") }.map(_ => succeed)
  }
}
