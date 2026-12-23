package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.remote.{PageRequest, Remote}
import com.anjunar.scalaee.ui.browser.{EventRule, Rendering}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.component.AbstractComponent.own
import com.anjunar.scalaee.ui.forms.CheckboxInput.checkboxInput
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.SelectInput.selectInput
import com.anjunar.scalaee.ui.forms.{CheckboxInput, Input, SelectInput, SelectOption}
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.FetchComponent.fetch
import com.anjunar.scalaee.ui.html.StyleDsl.*
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.{DocumentHead, HeadEntry}
import com.anjunar.scalaee.ui.statement.when

import scala.concurrent.Promise
import scala.concurrent.duration.*

/** Pages for what is between a document and the page that takes it over (docs/ARCHITECTURE.md 4.5, 6.8). */
object TestServed {

  /** `…/served`: the page is not the same as its document. `?status=410` says what the document is answered with. */
  def main(page: PageRequest): AbstractComponent = new Tag("main")({
    val isLive = Rendering.isLive
    val log    = Property(Vector.empty[String])
    page.http.getParameter("status").foreach(code => Remote.status(code.toInt))
    page.http.getParameter("fail").foreach(_ => throw new IllegalStateException("expected: a page that cannot be built"))
    if (page.address.contains("titled")) DocumentHead.requireCurrent.bind(HeadEntry.title(s"Served <${if (isLive) "live" else "written"}>"))
    DocumentHead.requireCurrent.bind(HeadEntry.meta("description", "One & \"two\""))
    if (isLive) { val _ = tag("p", "new") { text("Only the page has it") {} } }
    else { val _ = tag("aside", "gone", "class" -> "written") { text("Only the document has it") {} } }
    tag("p", "log") { text(log.map(_.mkString(", "))) {} }
    tag("p", "words", (if (isLive) "class" else "title") -> "words") {
      text("one ") {}
      text(if (isLive) "live " else "written ") {}
      tag("b") { text("<three>") {} }
      text(" & four") {}
    }
    tag("p", "styled") { style { maxWidth = "250px"; display = "inline-block" }; text("styled") {} }
    tag("div", "row") {
      on("click")(_ => log.set(log.get :+ "row"))
      val checked = checkboxInput("checked", standalone = true) { summon[CheckboxInput].setAttribute("id", "checked") }
      val marked  = checkboxInput("marked", standalone = true) { summon[CheckboxInput].setAttribute("id", "marked"); summon[CheckboxInput].value.set(true) }
      tag("p", "checks") { text(checked.value.map(value => s"$value ")) {}; text(marked.value.map(_.toString)) {} }
    }
    val colors = Seq("red", "green", "blue").map(color => SelectOption(color, color.capitalize))
    val color  = selectInput("color", colors, standalone = true) { summon[SelectInput].setAttribute("id", "color"); summon[SelectInput].value.set("green") }
    val shade  = selectInput("shade", colors, standalone = true) { summon[SelectInput].setAttribute("id", "shade"); summon[SelectInput].value.set("green") }
    tag("p", "chosen") { text(color.value.map(value => s"$value ")) {}; text(shade.value.map(_.toString)) {} }
    val first = input("first", standalone = true) { summon[Input].setAttribute("id", "first"); summon[Input].value.set("As it was") }
    val other = input("other", standalone = true) { summon[Input].setAttribute("id", "other"); summon[Input].value.set("As it was") }
    tag("p", "said") { text(first.value.map(value => s"$value, ")) {}; text(other.value.map(_.toString)) {} }
    // The page knows nothing of what these two hold.
    tag("input", "plain", "value" -> "plain") {}
    tag("textarea", "area") { text("area") {} }
    tag("details", "more") { tag("summary", "open") { text("More") {} }; text("There is more") {} }
    tag("form", "form") {
      on("submit", EventRule.prevent)(_ => log.set(log.get :+ "sent"))
      tag("button", "send") { text("Send") {} }
    }
  })

  /** `…/late`: whatever the page shows comes half a second after it was built, and nothing says that it will. Its document
    * has it all.
    */
  def late(page: PageRequest): AbstractComponent = new Tag("main")({
    val isThere = Property(!Rendering.isLive)
    val count   = Property(0)
    if (Rendering.isLive) own(summon[Tag].environment.dispatcher.schedule(500.millis)(isThere.set(true)))
    tag("h1") { text("Late") {} }
    when(isThere) {
      tag("p", "count") { text(count.map(_.toString)) {} }
      tag("button", "add", "type" -> "button") { on("click")(_ => count.set(count.get + 1)); text("add") {} }
      val name = input("name", standalone = true) { summon[Input].setAttribute("id", "name") }
      tag("p", "greeting") { text(name.value.map(value => s"Hello $value")) {} }
      (1 to 20).foreach(number => tag("p") { text(s"Line $number of a page that takes its time") {} })
    }
  })

  /** `…/loading`: the page asks for something that takes as long as `?millis=` says. */
  def loading(page: PageRequest): AbstractComponent = new Tag("main")({
    val found = Property("Nothing yet")
    Remote.later {
      Thread.sleep(page.http.getParameter("millis").fold(100L)(_.toLong))
      found.set("Found")
    }
    tag("p", "found") { text(found) {} }
  })

  /** `…/fetching`: a part of the page comes with a `Future`, after as long as `?millis=` says. */
  def fetching(page: PageRequest): AbstractComponent = new Tag("main")({
    val environment = summon[Tag].environment
    val answer      = Promise[String]()
    val _           = environment.dispatcher.schedule(page.http.getParameter("millis").fold(100L)(_.toLong).millis)(answer.success("Found"))
    tag("h1") { text("Fetching") {} }
    val _ = fetch(() => answer.future)(found => { val _ = tag("p", "found") { text(found) {} } })(_ => ())(using summon[Tag], environment.executionContext)
  })
}
