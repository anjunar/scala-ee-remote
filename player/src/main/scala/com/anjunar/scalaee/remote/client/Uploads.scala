package com.anjunar.scalaee.remote.client

import scala.scalajs.js

/** The files that the user chooses in a field of the page's `FileUpload` (docs/ARCHITECTURE.md 7.5): one after the other to
  * the address that the field has. What becomes of a file is the page's to tell; `failed` is for one that did not reach the
  * server.
  */
private[client] final class Uploads(failed: () => Unit) {
  private val waiting   = new js.Array[js.Function0[Unit]]
  private var isSending = false

  def take(field: js.Dynamic): Unit = {
    val to = field.getAttribute("data-remote-upload").asInstanceOf[String | Null]
    if (to != null) {
      val most  = js.Dynamic.global.Number(field.getAttribute("data-remote-most")).asInstanceOf[Double]
      val files = field.files
      var index = 0
      while (index < files.length.asInstanceOf[Int]) {
        val file = files.item(index)
        waiting.push(() => send(to, file, most))
        index += 1
      }
      // Or the same file could not be chosen again.
      field.value = ""
      if (!isSending) next()
    }
  }

  private def next(): Unit = {
    isSending = waiting.length > 0
    if (isSending) waiting.shift()()
  }

  private def send(to: String, file: js.Dynamic, most: Double): Unit = {
    val size    = file.size.asInstanceOf[Double]
    val kind    = file.`type`.asInstanceOf[String]
    val headers = js.Dynamic.literal(
      "Content-Type"  -> (if (kind.isEmpty) "application/octet-stream" else kind),
      "X-Remote-File" -> js.Dynamic.global.encodeURIComponent(file.name),
      "X-Remote-Size" -> size.toString
    )
    val request = js.Dynamic.literal(method = "POST", headers = headers, credentials = "same-origin", redirect = "manual", cache = "no-store")
    // The server would not take it, and says so without it.
    if (size <= most) request.body = file
    val lost: js.Function1[Any, Any]        = _ => { failed(); next() }
    val sent: js.Function1[js.Dynamic, Any] = response => { if (!response.ok.asInstanceOf[Boolean]) failed(); next() }
    val _ = js.Dynamic.global.fetch(to, request).`then`(sent, lost)
  }

  def close(): Unit = waiting.length = 0
}
