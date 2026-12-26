package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent, UiEnvironment}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.Button.button
import com.anjunar.scalaee.ui.html.EventDsl.onClick
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.memory.{PageMemory, Remembered, remembered}
import com.anjunar.scalaee.ui.ssr.UiServer
import org.scalatest.funsuite.AsyncFunSuite

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}

/** What a page has its browser keep, and what the page that is made again does with it (16.12). */
class PageStatesSpec extends AsyncFunSuite {
  import TestBrowser.until

  override implicit def executionContext: ExecutionContext = ExecutionContext.global

  /** Whose it is, in front of it. */
  private object Open extends RemoteStates {
    def close(state: String, user: Option[String]): String         = s"${user.getOrElse("")}:$state"
    def open(closed: String, user: Option[String]): Option[String] = Some(closed).filter(_.startsWith(user.getOrElse("") + ":")).map(_.dropWhile(_ != ':').drop(1))
  }

  private final class Page(told: Boolean => Unit = _ => ()) extends AbstractCustomComponent {
    override def compose(): Unit = DslLayer.render(this) {
      told(PageMemory.context.inject.exists(_.told))
      val count = remembered("count", 0)
      val note  = remembered("note", "")
      button("more")(onClick(_ => count.set(count.get + 1)))
      button("long")(onClick(_ => note.set("x" * 40_000)))
      button("none")(onClick(_ => { count.set(0); note.set("") }))
      text(count.map(n => s"count $n")) {}
    }
  }
  private def pages(settings: RemoteSettings = RemoteSettings.default.withStates(Open), told: Boolean => Unit = _ => ()): RemoteUi =
    new RemoteUi(_ => new Page(told), settings)

  private def shown(browser: TestBrowser): Future[Unit]          = until(browser.read().trees > 0)
  private def press(browser: TestBrowser, name: String): Unit    = { val _ = browser.click(browser.mirror.find("button").find(_.textContent == name).get) }
  private def kept(browser: TestBrowser): Seq[String]            = browser.read().kept.toSeq

  test("the browser gets what the page remembers, once for each change, and the next page begins with it") {
    val told    = mutable.ArrayBuffer.empty[Boolean]
    val ui      = pages(told = told += _)
    val browser = new TestBrowser(ui)
    for {
      _    <- shown(browser)
      _     = press(browser, "more")
      _    <- until(kept(browser) == Seq(""":["/","count","1"]"""))
      _     = press(browser, "more")
      _     = press(browser, "more")
      _    <- until(kept(browser).last == """:["/","count","3"]""")
      again = new TestBrowser(ui, state = kept(browser).last)
      _    <- shown(again)
      _     = assert(again.mirror.text.contains("count 3"))
      _     = press(again, "none")
      _    <- until(kept(again).lastOption.contains(""))
      // One whose page is still on the screen needs no word about it.
      back  = new TestBrowser(ui, state = kept(browser).last, token0 = "gone")
      _    <- shown(back)
    } yield {
      assert(back.mirror.text.contains("count 3"))
      assert(told.toSeq == Seq(true, true, false))
      assert(kept(browser).size <= 3)
    }
  }

  /** A page that cannot say what it remembers, `isBroken` as long, and shows its user each failure. */
  private final class Failing(isBroken: () => Boolean) {
    val failures = Property(0)
    val settings = RemoteSettings.default.withStates(Open).withEnvironment(_ =>
      new UiEnvironment(UiServer.environment().dispatcher, (_, _) => failures.set(failures.get + 1))
    )
    given Remembered[String] = Remembered.of[String](text => if (isBroken()) throw new IllegalStateException("no words") else text)(Some(_))
    val ui = new RemoteUi(_ => new AbstractCustomComponent {
      override def compose(): Unit = DslLayer.render(this) {
        val note = remembered("note", "")
        button("write")(onClick(_ => note.set(note.get + "x")))
        text(failures.map(n => s"$n failures")) {}
      }
    }, settings)
  }

  test("a page that fails for good at what it remembers does not do so all the time, and ends when nobody is there") {
    val failing = new Failing(() => true)
    val browser = new TestBrowser(failing.ui)
    for {
      _     <- shown(browser)
      _      = press(browser, "write")
      _     <- until(failing.failures.get == 1)
      _     <- until(failing.failures.get == 2)
      early  = browser.session.isOpen
      _     <- TestBrowser.untilWithin(20)(!browser.read().session.isOpen)
    } yield {
      assert(early)
      assert(browser.session.closed.map(_.code) == Some(RemoteConnection.Broken))
      // One for each half second, and no other one at the end.
      assert(failing.failures.get == 10)
      assert(failing.ui.size == 0)
    }
  }

  test("a page whose failure passes, or whose user goes on, goes on") {
    var isBroken = true
    val failing  = new Failing(() => isBroken)
    val browser  = new TestBrowser(failing.ui)
    for {
      _ <- shown(browser)
      _  = press(browser, "write")
      _ <- TestBrowser.untilWithin(10) { browser.read(); failing.failures.get == 8 }
      _  = press(browser, "write")
      _ <- TestBrowser.untilWithin(10) { browser.read(); failing.failures.get == 12 }
      _  = assert(browser.session.isOpen)
      _  = isBroken = false
      _ <- until(kept(browser).lastOption.contains(""":["/","note","xx"]"""))
    } yield assert(browser.session.isOpen && failing.failures.get <= 13)
  }

  test("a page that ends gives what it has at once") {
    val ui      = pages()
    val browser = new TestBrowser(ui)
    for {
      _ <- shown(browser)
      _  = press(browser, "more")
      _  = press(browser, "more")
      _  = ui.close()
    } yield assert(kept(browser).last == """:["/","count","2"]""")
  }

  test("what is of another address, of another user, or no state is not taken") {
    val ui = pages()
    def count(state: String, url: String = "/", who: Any = None): Future[String] = {
      val browser = new TestBrowser(ui, url, who, state = state)
      shown(browser).map(_ => browser.mirror.text.split("count ").last)
    }
    for {
      own     <- count(""":["/a","count","7"]""", "/a?b=c#d")
      other   <- count(""":["/a","count","7"]""", "/b")
      user    <- count("""ada:["/","count","7"]""")
      ada     <- count("""ada:["/","count","7"]""", who = RemoteCaller(None, Some("ada")))
      strange <- Future.sequence(Seq(":", ":{", ":[1]", """:["/","count"]""", """:["/","count","x"]""").map(count(_)))
    } yield assert((own, other, user, ada, strange.distinct) == ("7", "0", "0", "7", Seq("0")))
  }

  test("the state of another page stays where it is until this one has something itself") {
    val browser = new TestBrowser(pages(), "/sign-in", state = """ada:["/a","count","7"]""")
    for {
      _ <- shown(browser)
      _  = press(browser, "none")
      _ <- until(browser.read().done == 1)
      _  = assert(kept(browser).isEmpty)
      _  = press(browser, "more")
      _ <- until(kept(browser).nonEmpty)
    } yield assert(kept(browser) == Seq(""":["/sign-in","count","1"]"""))
  }

  test("what would be too large for a message stays out, and the rest is kept") {
    val browser = new TestBrowser(pages())
    for {
      _ <- shown(browser)
      _  = press(browser, "long")
      _  = press(browser, "more")
      _ <- until(kept(browser).nonEmpty)
    } yield assert(kept(browser) == Seq(""":["/","count","1"]"""))
  }

  test("a page whose settings keep nothing says nothing of it") {
    val browser = new TestBrowser(pages(RemoteSettings.default), state = """:["/","count","7"]""")
    for {
      _ <- shown(browser)
      _  = press(browser, "more")
      _ <- until(browser.read().mirror.text.contains("count 1"))
    } yield assert(kept(browser).isEmpty)
  }
}
