package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.ui.browser.{DomNodes, HostElement}
import com.anjunar.scalaee.ui.html.HeadEntry
import com.anjunar.scalaee.ui.remote.PageFrame
import org.scalajs.dom

import scala.scalajs.js

/** Where a page is shown, and what of the browser around it is the page's (docs/ARCHITECTURE.md 6.6). This one is a place
  * within something else, with an address that is nobody's but the page's.
  */
private[client] class Place(start: String) extends PageFrame {
  protected var current: String = start

  /** Hears when the browser has gone to another address by itself. */
  var moved: String => Unit = _ => ()

  /** The page's address, empty for the first page of its application. */
  final def address: String = current

  def navigate(address: String, replaces: Boolean): Unit = current = address

  /** Later, when the batch that says so is over, unless the user has gone elsewhere by then. */
  final def back(address: String): Unit = {
    val from = current
    val _    = dom.window.setTimeout(() => if (!isClosed && current == from) leaveFor(address), 0)
  }

  protected def leaveFor(address: String): Unit = {
    navigate(address, replaces = true)
    moved(address)
  }

  def scrollTo(element: HostElement | Null): Unit =
    if (element != null) DomNodes.raw(element).asInstanceOf[js.Dynamic].scrollIntoView()

  def describe(entries: List[HeadEntry], attributes: List[(String, String)]): Unit = ()

  /** As a click on a link that saves: a frame or a window would show what goes wrong in place of the page. */
  def download(address: String): Unit = {
    val link = dom.document.createElement("a").asInstanceOf[js.Dynamic]
    link.href = address
    link.download = ""
    val _ = dom.document.body.appendChild(link.asInstanceOf[dom.Node])
    link.click()
    link.remove()
  }

  def shown(isThere: Boolean): Unit = ()

  /** The page has ended, and the user goes elsewhere: whether that is up to this place. */
  def leave(): Unit = ()

  private var isClosed = false
  private var closing  = List.empty[() => Unit]

  protected final def listen(target: dom.EventTarget, events: String)(handler: dom.Event => Unit): Unit =
    events.split(" ").foreach { event =>
      val listener: js.Function1[dom.Event, Unit] = event => handler(event)
      target.addEventListener(event, listener, true)
      closing ::= (() => target.removeEventListener(event, listener, true))
    }

  /** Gives back what it took. */
  final def close(): Unit = {
    isClosed = true
    closing.foreach(_())
    closing = Nil
  }
}
