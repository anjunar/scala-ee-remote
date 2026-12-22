package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.remote.{IslandCode, PageRequest}
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.IslandInput
import com.anjunar.scalaee.ui.forms.IslandInput.islandInput
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.Island.give
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.statement.when

import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A form with an island in it, whose program the server gives out: `…/island?key=…`, with a record of its own for each key.
  * `long` in the address makes its text as long as that.
  */
object TestIslands {
  val code: IslandCode = IslandCode("note", getClass, "note.js", "note.css")

  /** For an application that does not give it out. */
  val unknown: IslandCode = IslandCode("unknown", getClass, "note.js")

  private val records = new ConcurrentHashMap[String, String]

  def main(page: PageRequest): AbstractComponent = {
    val key     = page.http.getParameter("key").getOrElse("default")
    val length  = page.http.getParameter("long").fold(0)(_.toInt)
    val used    = if (page.http.getParameter("unknown").isEmpty) code else unknown
    val isThere = Property(true)
    val tone    = Property("calm")
    val log     = Property("")
    new Tag("main")({
      tag("p", "log") { text(log) {} }
      tag("button", "merry", "type" -> "button") { on("click")(_ => tone.set("merry")); text("merry") {} }
      tag("button", "toggle", "type" -> "button") { on("click")(_ => isThere.set(!isThere.get)); text("toggle") {} }
      when(isThere) {
        val paper = new Paper
        paper.id.set(UUID.nameUUIDFromBytes(key.getBytes(UTF_8)))
        paper.text.set(records.getOrDefault(key, if (length == 0) "Hello" else "Lorem ipsum ".repeat(length / 12)))
        val _ = form("paper", paper) {
          on("submit", EventRule.prevent) { _ =>
            records.put(key, paper.text.get)
            log.set(s"saved ${paper.text.get.length} ${paper.text.get.takeRight(12)}")
            com.anjunar.scalaee.ui.forms.Form.saved()
          }
          val _ = islandInput("test-note", used.entries*)(_.text) {
            summon[IslandInput].setAttribute("id", "note")
            give("tone", tone)
            on("shouted")(event => log.set(event.detail))
          }
          tag("button", "save") { text("save") {} }
        }
        tag("p", "length") { text(paper.text.map(text => s"${text.length}")) {} }
      }
    })
  }
}

@reflect final class Paper {
  val id: Property[UUID]     = Property(UUID.randomUUID())
  val text: Property[String] = Property("")
}
