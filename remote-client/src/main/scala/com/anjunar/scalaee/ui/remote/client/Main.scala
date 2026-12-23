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
      new RemoteClient(dom.document, container, (opened, received, ended) => connect(path, opened, received, ended), script.getAttribute("data-wake")).start()
    }
    // A program in the head runs before the page is there, unless its element says `defer`.
    if (dom.document.asInstanceOf[js.Dynamic].readyState.asInstanceOf[String] == "loading")
      dom.document.addEventListener("DOMContentLoaded", (_: dom.Event) => begin())
    else begin()
  }

  // How many times in a row the server was there, but refused the connection.
  private var refusals = 0

  private def connect(
      path: String,
      opened: js.Function0[Unit],
      received: js.Function1[String, Unit],
      ended: js.Function1[Int, Unit]
  ): Pipe = {
    // The address of the page's own origin, with `ws` for `http` and `wss` for `https`.
    val address = new dom.URL(path, dom.document.location.href)
    address.protocol = if (address.protocol == "https:") "wss:" else "ws:"
    val socket = new dom.WebSocket(address.href)
    var isRefused = true
    socket.onopen = _ => {
      isRefused = false
      refusals = 0
      opened()
    }
    socket.onmessage = event => received(event.data.asInstanceOf[String])
    // A browser does not say why there is no connection. If the server answers for the page's address all the same, and that
    // twice, it has refused it: the session may have ended while the computer slept.
    socket.onclose = event =>
      if (!isRefused) ended(event.code)
      else
        dom.window.asInstanceOf[js.Dynamic]
          .fetch(dom.document.location.href, js.Dynamic.literal(method = "HEAD", redirect = "manual"))
          .`then`(
            (response: js.Dynamic) => {
              refusals = if (response.status.asInstanceOf[Int] < 500) refusals + 1 else 0
              ended(if (refusals > 1) RemoteClient.Refused else event.code)
            },
            (_: js.Any) => {
              refusals = 0
              ended(event.code)
            }
          )
    new Pipe {
      def send(text: String): Unit = socket.send(text)
      def close(): Unit            = socket.close()
    }
  }
}
