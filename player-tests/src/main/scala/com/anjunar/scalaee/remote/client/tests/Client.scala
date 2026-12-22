package com.anjunar.scalaee.remote.client.tests

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.remote.client.remoteView
import com.anjunar.scalaee.ui.browser.UiBrowser
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.ElementComponent
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.statement.when
import org.scalajs.dom

/** A page that runs in the browser and shows one of the server's (npm/browser-tests/test/view.spec.mjs). */
object Client {
  final class Tag(val tagName: String)(body: Tag ?=> Unit) extends ElementComponent {
    override def compose(): Unit = DslLayer.render(this)(body(using this))
  }

  def tag(name: String, id: String)(body: Tag ?=> Unit)(using AbstractComponent): Tag =
    DslLayer.child(new Tag(name)({ summon[Tag].setAttribute("id", id); body })) {}

  def main(args: Array[String]): Unit = {
    val _ = UiBrowser.render(dom.document.getElementById("root"))(if (dom.window.location.pathname.startsWith("/shell")) Shell.main() else page())
  }

  private def page(): Tag = {
    val count = Property(0)
    val shown = Property(true)
    val query = dom.window.location.search
    val inner = if (query.isEmpty) "/open/inside" else scala.scalajs.js.URIUtils.decodeURIComponent(query.drop(1))
    new Tag("main")({
      tag("button", "local-add") { on("click")(_ => count.set(count.get + 1)); text("add here") {} }
      tag("p", "local-count") { text(count.map(_.toString)) {} }
      tag("button", "toggle") { on("click")(_ => shown.set(!shown.get)); text("toggle") {} }
      when(shown) { remoteView("/_remote/open/start", inner) }
    })
  }
}
