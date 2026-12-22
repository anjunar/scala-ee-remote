package com.anjunar.scalaee.remote

import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.context.Context

import java.io.OutputStream

/** Files for the user of a page (docs/ARCHITECTURE.md 7.5). They go over HTTP and not over the page's WebSocket, which stays
  * free for the page. Those that the user sends come by a [[FileUpload]].
  *
  * {{{
  * on("click")(_ => RemoteFiles.current.download("customers.csv", "text/csv", customers.asCsv))
  * }}}
  */
trait RemoteFiles {

  /** The browser saves this content under this name, and the page stays as it is. */
  def download(name: String, contentType: String, content: Array[Byte]): Unit

  /** The same for a content that is written while the browser loads it. `write` runs when the browser asks, in the request
    * that it asks with: neither in the page's turn nor in its scope, so that nothing of the page is its to touch.
    */
  def download(name: String, contentType: String)(write: OutputStream => Unit): Unit
}

object RemoteFiles {
  private[remote] val FilesContext: Context[RemoteFiles] = Context.create("RemoteFiles")

  def current(using AbstractComponent): RemoteFiles =
    FilesContext.inject.getOrElse(throw new IllegalStateException("Only a page that runs on the server has files, and this is none."))
}
