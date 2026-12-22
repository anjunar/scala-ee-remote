package com.anjunar.scalaee.remote.client

import org.scalajs.dom

import scala.scalajs.js

/** What this end listens to outside of the page, all of it given back at the end. */
private[client] final class Listeners {
  private var closing = List.empty[() => Unit]

  /** `events` are the names, with a space between two. The browser cuts them: Scala's `split` has a regular expression's
    * whole engine behind it.
    */
  def add(target: dom.EventTarget, events: String)(handler: dom.Event => Unit): Unit = {
    val listener: js.Function1[dom.Event, Unit] = event => handler(event)
    val names                                   = events.asInstanceOf[js.Dynamic].split(" ").asInstanceOf[js.Array[String]]
    var index                                   = 0
    while (index < names.length) {
      val name = names(index)
      target.addEventListener(name, listener, true)
      closing ::= (() => target.removeEventListener(name, listener, true))
      index += 1
    }
  }

  def close(): Unit = {
    closing.foreach(_())
    closing = Nil
  }
}
