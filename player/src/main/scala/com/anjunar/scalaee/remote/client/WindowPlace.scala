package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.ui.browser.HostElement
import com.anjunar.scalaee.ui.html.{HeadEntry, HeadSink}
import com.anjunar.scalaee.ui.remote.PageFrame
import org.scalajs.dom

import scala.scalajs.js

/** The place of a page that has the window to itself (docs/ARCHITECTURE.md 6.6): the address line and the history are the
  * page's, and so are the document's title and what else it wants in the head.
  *
  * With each entry of the history is a name, under which its place on the page is kept, and the address of the entry it
  * was made from.
  *
  * @param title
  *   the document's title without the page's, if that one is shown
  * @param attributes
  *   the names of the attributes that the `<html>` element has from the page, with a space between two
  * @param language
  *   the document's language without the page's
  */
private[client] final class WindowPlace(title: js.UndefOr[String], attributes: js.UndefOr[String], language: String) extends Place(WindowPlace.shownAddress) {
  import WindowPlace.*

  private val window    = dom.window
  private val history   = window.history.asInstanceOf[js.Dynamic]
  private val positions = new Positions(null, "scala-ee-remote.window")
  private var entry     = state("remote")
  private var isLeaving = false

  history.scrollRestoration = "manual"
  if (entry.isEmpty) name(shownAddress) else positions.want(entry)
  listeners.add(window, "popstate")(_ => arrive())
  // By the time the browser says that it is at another entry, it may have scrolled there.
  listeners.add(window, "scroll")(_ => positions.keep(entry))
  listeners.add(window, "pagehide") { _ =>
    positions.keep(entry)
    positions.remember()
  }
  // The user scrolls, and knows better.
  listeners.add(window, "wheel touchstart pointerdown keydown")(_ => positions.forget())

  override def name: String = ""

  // --- the history ------------------------------------------------------------------------------------------------------

  /** Gives the entry shown a name, by which its place is found again. */
  private def name(address: String): Unit = {
    entry = freshName()
    history.replaceState(stateOf(entry, ""), "", address)
    positions.keep(entry)
  }

  private def state(name: String): String = {
    val state = history.state
    if (state == null || js.typeOf(state) != "object" || js.typeOf(state.selectDynamic(name)) != "string") ""
    else state.selectDynamic(name).asInstanceOf[String]
  }

  override def navigate(address: String, replaces: Boolean): Unit = {
    val from = current
    current = address
    if (!replaces) positions.keep(entry)
    positions.forget()
    if (replaces) history.replaceState(stateOf(entry, state("from")), "", address)
    else {
      entry = freshName()
      history.pushState(stateOf(entry, from), "", address)
      positions.keep(entry)
    }
  }

  // The browser goes in a moment, and what the page wants until then is no second way.
  override protected def leaveFor(address: String): Unit = if (!isLeaving) {
    if (PageFrame.isPage(state("from"), address)) {
      isLeaving = true
      history.back()
    } else super.leaveFor(address)
  }

  /** The browser is at another entry already, and the document is still the one of the entry before. */
  private def arrive(): Unit = {
    val address = shownAddress
    isLeaving = false
    entry = state("remote")
    // A link to a place of the page made it, and the browser has scrolled there.
    if (entry.isEmpty) {
      positions.forget()
      name(address)
    } else positions.want(entry)
    if (address != current) {
      current = address
      moved(address)
    } else shown(isThere = true)
  }

  // --- scrolling --------------------------------------------------------------------------------------------------------

  override def scrollTo(element: HostElement | Null): Unit = if (!positions.isWanted) {
    if (element == null) window.scrollTo(0, 0) else super.scrollTo(element)
  }

  override def shown(isThere: Boolean): Unit = if (isThere) positions.restore()

  // --- the document -----------------------------------------------------------------------------------------------------

  private val ownTitle     = title.getOrElse(dom.document.title)
  private var shownEntries = List.empty[(String, dom.Element)]
  private var before       = List.empty[(String, String | Null)] // the `<html>` element's own attributes
  private val html         = dom.document.documentElement

  // The server has written into the document what the page wants there.
  locally {
    val entries = dom.document.head.querySelectorAll(s"[${HeadSink.Marker}]")
    var index   = 0
    while (index < entries.length) {
      val element = entries.item(index).asInstanceOf[dom.Element]
      shownEntries ::= (element.getAttribute(HeadSink.Marker), element)
      index += 1
    }
    if (attributes.isDefined) attributes.get.asInstanceOf[js.Dynamic].split(" ").asInstanceOf[js.Array[String]].foreach { name =>
      before ::= (name, if (name == "lang") language else null)
    }
  }

  override def describe(entries: List[HeadEntry], attributes: List[(String, String)]): Unit = {
    var next  = List.empty[(String, dom.Element)]
    var named = ownTitle
    entries.foreach { entry =>
      if (entry.tagName == "title") named = if (entry.text.isEmpty) "" else entry.text.get
      else {
        val known   = shownEntries.find(shown => shown._1 == entry.key && shown._2.tagName.toLowerCase == entry.tagName)
        val element = if (known.isEmpty) dom.document.createElement(entry.tagName) else known.get._2
        write(element, entry)
        if (known.isEmpty) { val _ = dom.document.head.appendChild(element) }
        next ::= (entry.key, element)
      }
    }
    if (dom.document.title != named) dom.document.title = named
    shownEntries.foreach(shown => if (!next.exists(_._2 eq shown._2)) shown._2.asInstanceOf[js.Dynamic].remove())
    shownEntries = next

    before.foreach { (name, value) =>
      if (!attributes.exists(_._1 == name)) if (value == null) html.removeAttribute(name) else html.setAttribute(name, value)
    }
    before = before.filter((name, _) => attributes.exists(_._1 == name))
    attributes.foreach { (name, value) =>
      if (!before.exists(_._1 == name)) before ::= (name, html.getAttribute(name))
      html.setAttribute(name, value)
    }
  }

  private def write(element: dom.Element, entry: HeadEntry): Unit = {
    val names = element.asInstanceOf[js.Dynamic].getAttributeNames().asInstanceOf[js.Array[String]]
    names.foreach(name => if (!entry.attributes.exists(_._1 == name)) element.removeAttribute(name))
    entry.attributes.foreach((name, value) => if (element.getAttribute(name) != value) element.setAttribute(name, value))
    val text = if (entry.text.isEmpty) "" else entry.text.get
    if (element.textContent != text) element.textContent = text
  }

  override def leave(): Unit = window.location.reload()
}

private object WindowPlace {
  def shownAddress: String = {
    val location = dom.window.location
    location.pathname + location.search + location.hash
  }

  private def stateOf(entry: String, from: String): js.Object = js.Dynamic.literal(remote = entry, from = from)

  private var names = 0

  /** Of its own in all documents that the window has shown. */
  private def freshName(): String = {
    names += 1
    "e" + js.Date.now() + "." + names
  }
}
