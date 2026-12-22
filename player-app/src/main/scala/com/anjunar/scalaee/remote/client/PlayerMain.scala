package com.anjunar.scalaee.remote.client

import org.scalajs.dom

/** The player in the server library's JAR: opens the page of the element that has a start. */
object PlayerMain {
  def main(args: Array[String]): Unit = {
    val host = dom.document.querySelector("[data-remote]")
    if (host != null) { val _ = RemoteClient.open(host, host.getAttribute("data-remote")) }
  }
}
