package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.Markup.escape
import com.anjunar.scalaee.servlet.http.HttpServletRequest

/** The document a browser gets before the page (docs/ARCHITECTURE.md 4.3). An application that writes its own puts `head`
  * into its head and `body` where the page goes. Neither has a script or a style of its own in the text, so that a content
  * security policy of `script-src 'self'; style-src 'self'` holds.
  */
final class RemoteDocument private[remote] (
    val request: HttpServletRequest,
    /** The language the document is in. */
    val language: String,
    val title: String,
    /** The player and the style sheets. */
    val head: String,
    /** The element the page goes into. */
    val body: String
) {

  /** The document as `RemoteSettings` describes it. */
  def html: String =
    s"""<!DOCTYPE html>
       |<html lang="${escape(language)}">
       |<head>
       |<meta charset="utf-8">
       |<meta name="viewport" content="width=device-width, initial-scale=1">
       |<title>${escape(title)}</title>
       |$head
       |</head>
       |<body>
       |$body
       |</body>
       |</html>
       |""".stripMargin
}
