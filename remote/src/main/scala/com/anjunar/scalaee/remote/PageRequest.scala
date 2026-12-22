package com.anjunar.scalaee.remote

import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpSession}

/** What a page is opened for (docs/ARCHITECTURE.md 4.2): what the browser says of itself, which is a stranger's word, and
  * who the server knows it to be.
  */
final class PageRequest private[remote] (
    /** The address in the browser's address line, with the context path, the query and the fragment: what a `Router`
      * begins with. Within another application it is that one's, and may be any.
      */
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
    /** The HTTP session of the browser, if it has one. When it ends, so do all its pages; a handler that signs out
      * invalidates it.
      */
    val session: Option[HttpSession],
    /** The page as an HTTP request, for what asks one who is there, which host was called or what a header says: the
      * address is the page's, everything else is from the request with which the browser connected. It has no body and
      * no response.
      */
    val http: HttpServletRequest
) {

  /** The headers the browser connected with, for calls that carry on who is there. */
  def headers: Seq[(String, String)] = http.headerNames.flatMap(name => http.getHeaders(name).map(name -> _))

  override def toString: String = s"PageRequest(${PageRequest.path(address)})"
}

private[remote] object PageRequest {

  /** An address as it may stand in a log: what follows the path can be somebody's. */
  def path(address: String): String = address.takeWhile(char => char != '?' && char != '#')
}
