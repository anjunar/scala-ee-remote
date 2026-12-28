package com.anjunar.scalaee.ui.remote.testkit

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.ui.browser.{EventRule, Keys, PrimaryClick}
import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.AttributeDsl.setAttribute
import com.anjunar.scalaee.ui.html.Button.button
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.ElementComponent
import com.anjunar.scalaee.ui.html.EventDsl.{on, onClick, onWindow}
import com.anjunar.scalaee.ui.html.PropertyDsl.{property, setProperty}
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.remote.RemoteUi
import org.scalatest.funsuite.AnyFunSuite

import scala.collection.mutable
import scala.concurrent.duration.DurationInt

/** A page without a server, and what the user of a test can do with it. */
class TestPageSpec extends AnyFunSuite {
  private final class Tag(val tagName: String, attributes: Seq[(String, String)], body: Tag ?=> Unit) extends ElementComponent {
    override def compose(): Unit = DslLayer.render(this) {
      attributes.foreach((name, value) => setAttribute(name, value))
      body(using this)
    }
  }
  private def tag(name: String, attributes: (String, String)*)(body: Tag ?=> Unit)(using AbstractComponent): Tag =
    DslLayer.child(new Tag(name, attributes, body)) {}

  private final class Block(body: AbstractComponent ?=> Unit) extends AbstractCustomComponent {
    override def compose(): Unit = DslLayer.render(this)(body(using this))
  }
  private def page(body: AbstractComponent ?=> Unit): TestPage = TestPage(new RemoteUi(_ => new Block(body)), "/start?a=b")

  test("a click is answered when it returns, and what comes later is waited for") {
    val state = Property("new")
    val shown = page {
      button("Save") { onClick { _ => state.set("saving"); RemoteUi.later { Thread.sleep(30); state.set("saved") } } }
      div(text(state) {})
    }
    assert(shown.address == "/start?a=b")
    shown.button("Save").click()
    assert(state.get != "new")
    shown.await(shown.text == "Save\nsaved")
  }

  test("the browser follows the rules of the listeners, and tells what they want") {
    val log   = mutable.ArrayBuffer.empty[String]
    val shown = page {
      div {
        setAttribute("id", "outer")
        on("click", EventRule.any.ignoreInside("button")) { _ => log += "beside" }
        on("click", EventRule.any.onlySelf) { _ => log += "self" }
        on("keydown", Keys("Enter", "x").plain) { event => log += s"key ${event.key}" }
        onWindow("keydown", Keys("s").withShortcut.prevent) { _ => log += "save" }
        button("Stop")(on("click", PrimaryClick.stop)(_ => log += "stopped"))
        button("In")(onClick(event => log += s"in ${event.shift}"))
      }
    }
    shown.button("Stop").click()
    shown.button("In").click(shift = true)
    shown.one("#outer").click()
    assert(log.toSeq == Seq("stopped", "in true", "beside", "self"))
    log.clear()
    shown.button("In").press("x")
    shown.button("In").press("x", ctrl = true)
    shown.button("In").press("y")
    shown.button("In").press("s", ctrl = true)
    // A button is pressed by the key as well.
    shown.button("In").press("Enter")
    assert(log.toSeq == Seq("key x", "save", "key Enter", "in false"))
  }

  test("a form is filled in and sent as in a browser") {
    val log      = mutable.ArrayBuffer.empty[String]
    var controls = Map.empty[String, Tag]
    val shown    = page {
      tag("form") {
        on("submit", EventRule.prevent) { _ =>
          log += controls.toSeq.sortBy(_._1).map { (name, control) =>
            given Tag = control
            s"$name=${if (name.startsWith("is")) property[Boolean]("checked").get else property[String]("value").get}"
          }.mkString(",")
        }
        tag("label", "for" -> "name")(text("Your name") {})
        controls += "name" -> tag("input", "id" -> "name", "name" -> "name") { on("change")(_ => log += "name changed"); on("blur")(_ => log += "blur") }
        controls += "isGood" -> tag("input", "type" -> "checkbox", "name" -> "good", "aria-label" -> "Good") {}
        controls += "isRed" -> tag("input", "type" -> "radio", "name" -> "colour", "value" -> "red", "aria-label" -> "Red") { setProperty("checked", true) }
        controls += "isBlue" -> tag("input", "type" -> "radio", "name" -> "colour", "value" -> "blue", "aria-label" -> "Blue") {}
        controls += "size" -> tag("select", "name" -> "size") {
          tag("option", "value" -> "s")(text("Small") {})
          tag("option", "value" -> "l")(text("Large") {})
        }
        tag("button")(text("Send") {})
      }
    }
    shown.field("Your name").enter("Ada")
    assert(log.isEmpty)
    shown.field("Good").click()
    assert(log.toSeq == Seq("name changed", "blur"))
    shown.field("Blue").click()
    assert(shown.field("Blue").isChecked && !shown.field("Red").isChecked)
    shown.field("size").choose("Large")
    shown.button("Send").click()
    assert(log.last == "isBlue=true,isGood=true,isRed=false,name=Ada,size=l")
    shown.field("name").enter("Grace")
    shown.field("name").press("Enter")
    assert(log.last.contains("name=Grace"))

    // Another page at the same address, which knows nothing of the first.
    shown.remake()
    assert(shown.field("Your name").value == "Grace" && shown.field("Good").isChecked && shown.field("Blue").isChecked && shown.field("size").value == "l")
    shown.button("Send").click()
    assert(log.last == "isBlue=true,isGood=true,isRed=false,name=Grace,size=l")
  }

  test("what no user could do fails, and says why") {
    val shown = page {
      button("Off")(setProperty("disabled", true))
      div { setAttribute("hidden", ""); button("Hidden")(onClick(_ => ())) }
      tag("input", "name" -> "fixed", "readonly" -> "") {}
      button("Twice")(onClick(_ => ()))
      button("Twice")(onClick(_ => ()))
      tag("a", "href" -> "/elsewhere")(text("Away") {})
    }
    shown.patience = 50.millis
    def why(does: => Unit): String = intercept[AssertionError](does).getMessage
    assert(why(shown.button("Off").click()).contains("it is disabled"))
    assert(why(shown.button("Hidden").click()).contains("There is no button 'Hidden'"))
    assert(why(shown.field("fixed").enter("x")).contains("read only"))
    assert(why(shown.button("Twice").click()).contains("There are 2 of button 'Twice'"))
    assert(why(shown.link("Away").click()).contains("leaves the page to /elsewhere"))
    assert(!shown.text.contains("Hidden"))
  }

  test("a link to a place on the page leaves nothing, and Back leads from it") {
    val shown = page {
      tag("a", "href" -> "#end")(text("To the end") {})
      tag("a", "href" -> "/start?a=b#top")(text("To the top") {})
      tag("a", "href" -> "/start#top")(text("Without the query") {})
      tag("p", "id" -> "end")(text("The end") {})
    }
    shown.link("To the end").click()
    assert(shown.address == "/start?a=b#end")
    shown.link("To the end").click()
    shown.link("To the top").click()
    assert(shown.address == "/start?a=b#top")
    shown.back()
    assert(shown.address == "/start?a=b#end")
    shown.back()
    assert(shown.address == "/start?a=b")
    assert(intercept[AssertionError](shown.link("Without the query").click()).getMessage.contains("leaves the page to /start#top"))
  }

  test("selectors are those of a style sheet") {
    val shown = page {
      div {
        setAttribute("class", "box wide")
        tag("section", "data-kind" -> "main part")(tag("p", "id" -> "one")(text("1") {}))
        tag("p")(text("2") {})
      }
    }
    def texts(selector: String): Seq[String] = shown.all(selector).map(_.text)
    assert(texts("p") == Seq("1", "2"))
    assert(texts(".box > p") == Seq("2"))
    assert(texts("div.wide section p, #none") == Seq("1"))
    assert(texts("""[data-kind~="part"] > #one""") == Seq("1"))
    assert(texts("[data-kind^=main] *") == Seq("1"))
    assert(texts("p:not(#one)") == Seq("2"))
    intercept[IllegalArgumentException](texts("p:first-child"))
  }

  test("what is done while the connection is lost is done once when it is back") {
    val count = Property(0)
    val shown = page {
      button("Add")(onClick(_ => count.set(count.get + 1)))
      div(text(count.map(_.toString)) {})
    }
    shown.button("Add").click()
    shown.lose()
    shown.button("Add").click()
    shown.button("Add").click()
    assert(shown.text == "Add\n1")
    shown.comeBack()
    assert(shown.text == "Add\n3")
    shown.close()
  }

  test("a page that is left alone is parked, and has with its user what they have entered") {
    val shown = page {
      val name = Property("")
      tag("input", "name" -> "name") {
        val self = summon[Tag]
        on("input")(_ => name.set(property[String]("value").getOrElse("")))
        self.own(name.observe(setProperty("value", _)))
      }
      div(text(name.map(_.toUpperCase)) {})
      button("Play")(onClick(_ => RemoteUi.keepOpen()))
    }
    shown.field("name").enter("ada")
    assert(shown.leaveAlone())
    assert(shown.text.contains("ADA"))
    assertThrows[AssertionError](shown.button("Play").click())
    shown.wake()
    assert(shown.text.contains("ADA") && shown.field("name").value == "ada")
    shown.button("Play").click()
    assert(!shown.leaveAlone())
    shown.close()
  }
}
