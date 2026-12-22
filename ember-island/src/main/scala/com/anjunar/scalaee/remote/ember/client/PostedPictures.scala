package com.anjunar.scalaee.remote.ember.client

import ember.editor.actions.{ActionText, PickedPicture, PictureStore}
import ember.editor.core.EditorError
import ember.editor.toolbar.ToolbarFailure
import org.scalajs.dom

import scala.scalajs.js
import scala.scalajs.js.typedarray.Uint8Array

/** Sends a picture that the user has chosen to an address of the application's, which answers with the address that the
  * document has it at (docs/ARCHITECTURE.md 7.7).
  */
private[client] final class PostedPictures(to: String, words: ActionText) extends PictureStore {
  def store(picture: PickedPicture, done: Either[EditorError, String] => Unit): Unit = {
    val failed: js.Function1[Any, Any]          = _ => done(Left(ToolbarFailure(words("picture-refused", picture.name))))
    val stored: js.Function1[String, Any]       = address => done(Right(address.trim))
    val answered: js.Function1[js.Dynamic, Any] = answer =>
      if (answer.ok.asInstanceOf[Boolean]) answer.text().`then`(stored, failed) else failed(())
    val headers = js.Dynamic.literal("Content-Type" -> picture.mimeType, "X-File-Name" -> js.URIUtils.encodeURIComponent(picture.name))
    val request = js.Dynamic.literal(method = "POST", headers = headers, credentials = "same-origin", body = bytes(picture.source))
    val _       = js.Dynamic.global.fetch(to, request).`then`(answered, failed)
  }

  /** The bytes of a `data:` address. A `fetch` of it would need the page's policy to allow that. */
  private def bytes(address: String): Uint8Array = {
    val raw   = dom.window.atob(address.substring(address.indexOf(',') + 1))
    val bytes = new Uint8Array(raw.length)
    var index = 0
    while (index < raw.length) {
      bytes(index) = raw.charAt(index).toShort
      index += 1
    }
    bytes
  }
}
