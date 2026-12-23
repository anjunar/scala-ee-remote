package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.remote.{PageRequest, Remote}
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.component.AbstractComponent.own
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.forms.Input
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.TextAreaInput
import com.anjunar.scalaee.ui.forms.TextAreaInput.textAreaInput
import com.anjunar.scalaee.ui.html.ElementComponent
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.statement.foreach

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

/** The pages of the tests, by the last part of their address. */
object TestPages {

  private val counts = new ConcurrentHashMap[Int, AtomicInteger]

  /** How many pages the server at this port has built and not unmounted: the suites run side by side. */
  def living(port: Int): AtomicInteger = counts.computeIfAbsent(port, _ => new AtomicInteger)

  final class Tag(val tagName: String)(body: Tag ?=> Unit) extends ElementComponent {
    override def compose(): Unit = DslLayer.render(this)(body(using this))
  }

  def tag(name: String, id: String = "", attributes: (String, String)*)(body: Tag ?=> Unit)(using AbstractComponent): Tag =
    DslLayer.child(new Tag(name)({
      if (id.nonEmpty) summon[Tag].setAttribute("id", id)
      attributes.foreach((key, value) => summon[Tag].setAttribute(key, value))
      body
    })) {}

  def of(page: PageRequest): AbstractComponent = {
    val path = page.address.takeWhile(char => char != '?' && char != '#')
    val kind = if (path.contains("/routes")) "routes" else path.split('/').lastOption.getOrElse("")
    kind match {
      case "routes" => TestRoutes.main(path.take(path.indexOf("/routes") + "/routes".length), page.address)
      case "files"  => TestFiles.main
      case "office" => TestOffice.main
      case "client" => TestForms.main(page)
      case "island" => TestIslands.main(page)
      case "document" => TestDocuments.main(page)
      case "tasks"  => TestTasks.main(page)
      case "served" | "titled" => TestServed.main(page)
      case "late"    => TestServed.late(page)
      case "loading" => TestServed.loading(page)
      case "fetching" => TestServed.fetching(page)
      case "tables" | "rows" | "grown" | "boxed" | "list" | "windows" | "editors" => TestTables.of(kind)
      case "broken" => throw new IllegalStateException("expected: a page that cannot be built")
      case "large"  => new Tag("main")({ (1 to 200).foreach(number => tag("p") { text(s"$number") {} }) })
      case _        => new Tag("main")(everything(page, kind))
    }
  }

  private def everything(page: PageRequest, kind: String)(using Tag): Unit = {
    val alive = living(page.http.localPort)
    alive.incrementAndGet()
    own(com.anjunar.scalaee.property.Subscription.onClose { val _ = alive.decrementAndGet() })
    val count = Property(0)
    val log   = Property(Vector.empty[String])
    val rows  = ListProperty[String]()
    def say(what: String): Unit = log.set(log.get :+ what)

    tag("p", "about") { text(s"${page.address} ${page.language} ${page.timeZone} ${page.width}x${page.height} ${page.user.getOrElse("nobody")}") {} }
    tag("p", "count") { text(count.map(_.toString)) {} }
    tag("p", "log") { text(log.map(_.mkString(", "))) {} }

    button("add") { count.set(count.get + 1) }
    button("row") { rows.add(s"row ${rows.size + 1}") }
    button("slow") { Thread.sleep(3000); say("slow") }
    button("sleepy") { Thread.sleep(400); say("sleepy") }
    button("fail") { throw new IllegalStateException("expected: a handler that fails") }
    button("many") { (1 to 2000).foreach(number => rows.add(s"row $number")) }
    tag("button", "pay", "type" -> "button") {
      on("click", EventRule.any.oneAtATime) { _ => say("paid") }
      text("pay") {}
    }

    tag("form", "form") {
      on("submit", EventRule.prevent) { _ => say("sent") }
      val name = input("name", standalone = true) { summon[Input].setAttribute("id", "name") }
      tag("p", "greeting") { text(name.value.map(value => s"Hello $value")) {} }
      val notes = textAreaInput("notes", standalone = true) { summon[TextAreaInput].setAttribute("id", "notes") }
      tag("p", "length") { text(notes.value.map(value => s"${value.length}")) {} }
      tag("button", "send") { text("send") {} }
    }

    tag("ul", "rows") { foreach(rows)(row => tag("li") { text(row) {} }) }
    if (kind == "kept") Remote.keepOpen()
    // A page that changes without its user.
    if (page.address.contains("ticking"))
      own(summon[Tag].environment.dispatcher.interval(100.millis)(count.set(count.get + 1)))
  }

  private def button(id: String)(does: => Unit)(using AbstractComponent): Tag =
    tag("button", id, "type" -> "button") {
      on("click") { _ => does }
      text(id) {}
    }
}
