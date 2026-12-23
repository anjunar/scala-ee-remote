package com.anjunar.scalaee.ui.remote.client

import org.scalajs.dom

import scala.scalajs.js

/** The program that a remote page's head names (`RemoteClient.script`): it shows the page over a WebSocket at the path
  * that its element says, in the whole document or in the element that `data-root` selects.
  */
object Main {
  def main(args: Array[String]): Unit = {
    val script   = dom.document.asInstanceOf[js.Dynamic].currentScript.asInstanceOf[dom.Element]
    val path     = script.getAttribute("data-socket")
    val selector = script.getAttribute("data-root")

    def begin(): Unit = {
      val container = if (selector == null) dom.document else dom.document.querySelector(selector)
      new RemoteClient(dom.document, container, (opened, received, ended) => connect(path, opened, received, ended)).start()
    }
    // A program in the head runs before the page is there, unless its element says `defer`.
    if (dom.document.asInstanceOf[js.Dynamic].readyState.asInstanceOf[String] == "loading")
      dom.document.addEventListener("DOMContentLoaded", (_: dom.Event) => begin())
    else begin()
  }

  private def connect(
      path: String,
      opened: js.Function0[Unit],
      received: js.Function1[String, Unit],
      ended: js.Function0[Unit]
  ): Pipe = {
    // The address of the page's own origin, with `ws` for `http` and `wss` for `https`.
    val address = new dom.URL(path, dom.document.location.href)
    address.protocol = if (address.protocol == "https:") "wss:" else "ws:"
    val socket = new dom.WebSocket(address.href)
    socket.onopen = _ => opened()
    socket.onmessage = event => received(event.data.asInstanceOf[String])
    socket.onclose = _ => ended()
    new Pipe {
      def send(text: String): Unit = socket.send(text)
      def close(): Unit            = socket.close()
    }
  }
}
