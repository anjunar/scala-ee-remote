package com.anjunar.scalaee.remote.client

import org.scalajs.dom

/** The player in the server library's JAR: opens the page of each element that has a start. */
object PlayerMain {
  def main(args: Array[String]): Unit = {
    val hosts = dom.document.querySelectorAll("[data-remote]")
    var index = 0
    while (index < hosts.length) {
      val host = hosts(index)
      val _    = RemoteClient.open(host, host.getAttribute("data-remote"))
      index += 1
    }
  }
}
