package com.anjunar.scalaee.remote

import com.anjunar.scalaee.servlet.http.HttpSession

/** What a page is opened for (docs/ARCHITECTURE.md 4.2): what the browser says of itself, which is a stranger's word, and
  * who the server knows it to be.
  */
final class PageRequest private[remote] (
    /** The path and the query in the browser's address line, with the context path. */
    val address: String,
    /** The document's language, a language tag. */
    val language: String,
    /** The name of the browser's time zone, `Europe/Berlin` for one; empty if it does not tell. */
    val timeZone: String,
    /** The size of the browser's window in CSS pixels. */
    val width: Int,
    val height: Int,
    /** Who is signed in, as `RemoteSettings.user` says. */
    val user: Option[String],
    /** The HTTP session of the browser, if it has one. When it ends, so does the page. */
    val session: Option[HttpSession]
) {
  override def toString: String = s"PageRequest(${address.takeWhile(_ != '?')})"
}
