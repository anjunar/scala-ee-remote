package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.ui.browser.UrlScope
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.html.{DocumentHead, HeadEntry}
import org.scalajs.dom

import scala.scalajs.js

/** The place of a page within an application that runs in the browser and has a router (docs/ARCHITECTURE.md 6.6): the
  * address is the application's, and its router takes the page along. The history is touched by nobody else: the page
  * goes back with the application's router, and that a way of the user's was one back is what the window says.
  *
  * The application's router scrolls to the top of a page that is new. For the way back the browser would restore how far
  * the page was scrolled, and cannot, since it is not there yet: this place does.
  *
  * What the page wants in the head goes to the application's `DocumentHead`, over what is there, and goes with the page.
  */
private[client] final class ScopePlace(scope: UrlScope, component: AbstractComponent, host: dom.Element) extends Place(scope.url) {
  private val window    = dom.window
  private val positions = new Positions(host, "scala-ee-remote.scope")

  // The page of a document that is loaded again, or of an entry that the user has just come back to.
  if (ScopePlace.isReturn) positions.want(current)
  listeners.add(window, "scroll")(_ => positions.keep(current))
  listeners.add(window, "pagehide") { _ =>
    positions.keep(current)
    positions.remember()
  }
  listeners.add(window, "wheel touchstart pointerdown keydown")(_ => positions.forget())

  private val document = DocumentHead.current(using component)
  private val head     = if (document.isEmpty) null else document.get.handle(component)

  private val changes = scope.changes
  if (changes.isDefined) {
    val _ = component.own(changes.get.observe { next =>
      // The same address twice is no navigation: one of them was the page's own.
      if (next != current) {
        if (ScopePlace.isReturn) positions.want(next)
        else {
          positions.keep(current)
          positions.forget()
        }
        current = next
        moved(next)
      }
    })
  }

  override def name: String = ""

  override def navigate(address: String, replaces: Boolean): Unit = {
    if (!replaces) positions.keep(current)
    positions.forget()
    current = address
    scope.navigate(address, replaces)
  }

  override protected def leaveFor(address: String): Unit = scope.back(address)

  override def shown(isThere: Boolean): Unit = if (isThere) positions.restore()

  override def describe(entries: List[HeadEntry], attributes: List[(String, String)]): Unit =
    if (head == null) super.describe(entries, attributes) else head.set(entries*)
}

private object ScopePlace {
  private var returned = {
    // How the document came to be; a page that is opened in it later is nobody's return.
    val entries = js.Dynamic.global.performance.getEntriesByType("navigation").asInstanceOf[js.Array[js.Dynamic]]
    if (entries.length > 0 && entries(0).`type`.asInstanceOf[String] != "navigate") js.Date.now() else 0.0
  }
  dom.window.addEventListener("popstate", (_: dom.Event) => returned = js.Date.now(), true)

  /** Whether the user has gone Back or Forward just now: an application may load a route's code first. */
  def isReturn: Boolean = js.Date.now() - returned < 1000
}
