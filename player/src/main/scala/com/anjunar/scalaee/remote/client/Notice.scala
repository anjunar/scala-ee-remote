package com.anjunar.scalaee.remote.client

import org.scalajs.dom

import scala.scalajs.js

/** What the player says by itself: one line at the window's edge, which a screen reader reads out. */
private[client] final class Notice(host: dom.Element) {
  // It is there before it says something, or nobody would read it out.
  private val element = host.appendChild(dom.document.createElement("div")).asInstanceOf[dom.Element]
  private var timer   = 0
  element.setAttribute("class", "scala-ee-remote-notice")
  element.setAttribute("role", "status")

  /** With a button that loads the page again, if there is a text for it; for `duration` milliseconds, or 0. */
  def show(text: String, reload: String | Null, duration: Int = 0): Unit = {
    hide()
    if (text.nonEmpty) write(text, reload, duration)
  }

  private def write(text: String, reload: String | Null, duration: Int): Unit = {
    val line = dom.document.createElement("span")
    line.textContent = text
    element.appendChild(line)
    if (reload != null) {
      val button                                = dom.document.createElement("button")
      val load: js.Function1[dom.Event, Unit] = _ => dom.window.location.reload()
      button.setAttribute("type", "button")
      button.textContent = reload
      button.addEventListener("click", load)
      element.appendChild(button)
    }
    if (duration > 0) {
      val end: js.Function0[Any] = () => hide()
      timer = dom.window.setTimeout(end, duration)
    }
  }

  def hide(): Unit = {
    dom.window.clearTimeout(timer)
    element.textContent = ""
  }
}
