package com.anjunar.scalaee.ui.remote.client

import org.scalajs.dom

import scala.scalajs.js

/** The files that the user chooses in a field of the page's `FileUpload` (docs/ARCHITECTURE.md 16.11): one after the other to the
  * address that the field has by then. What becomes of a file is the page's to say; of one that has not reached the server the
  * field tells it by an event.
  */
private[client] final class Uploads {
  private val waiting = js.Array[js.Function0[Unit]]()

  /** Whether a file is on its way. */
  var isSending = false

  /** Takes the files out of `element`, if it is such a field. */
  def take(element: dom.Element): Unit =
    if (element.hasAttribute(Uploads.To)) {
      val field = element.asInstanceOf[js.Dynamic]
      js.Dynamic.global.Array.from(field.files).forEach(((file: js.Dynamic) => { val _ = waiting.push(() => send(element, file)) }): js.Function1[js.Dynamic, Unit])
      // Or the same file could not be chosen again.
      field.value = ""
      if (!isSending) next()
    }

  private def next(): Unit = {
    isSending = waiting.length > 0
    if (isSending) waiting.shift()()
  }

  private def send(field: dom.Element, file: js.Dynamic): Unit = {
    val kind    = file.selectDynamic("type")
    val size    = file.size.asInstanceOf[Double]
    val request = js.Dynamic.literal(
      method = "POST",
      headers = js.Dynamic.literal("Content-Type" -> (if (kind == "".asInstanceOf[js.Any]) "application/octet-stream" else kind), "X-File-Name" -> js.Dynamic.global.encodeURIComponent(file.name), "X-File-Size" -> size.toString)
    )
    // One that the server would not take it refuses without having it.
    if (size <= js.Dynamic.global.Number(field.getAttribute(Uploads.Most)).asInstanceOf[Double]) request.body = file
    def lose(): Unit = {
      val _ = field.dispatchEvent(js.Dynamic.newInstance(js.Dynamic.global.CustomEvent)(Uploads.Lost, js.Dynamic.literal(detail = file.name)).asInstanceOf[dom.Event])
    }
    val _ = js.Dynamic.global.fetch(field.getAttribute(Uploads.To), request).`then`(
      // What the page refuses it has said itself.
      (response: js.Dynamic) => { if (response.status == 404.asInstanceOf[js.Any]) lose(); next() },
      (_: js.Any) => { lose(); next() }
    )
  }
}

private object Uploads {
  final val To   = "data-ui-upload"
  final val Most = "data-ui-most"
  final val Lost = "ui-upload-lost"
}
