package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.Markup.escape
import com.anjunar.scalaee.servlet.http.HttpServletRequest

/** The document a browser gets first, with the page as HTML in it (docs/ARCHITECTURE.md 4.3). An application that writes
  * its own puts `head` into its head and `body` where the page goes, as they are. What it writes itself may have no script
  * and no style of its own in the text: the document goes out with a policy that a browser refuses them by
  * (`RemoteSettings.contentSecurityPolicy`).
  */
final class RemoteDocument private[remote] (
    val request: HttpServletRequest,
    /** The language the document is in: what the page says, or the first one that the browser wants. */
    val language: String,
    /** The page's title, or that of the application for a page that has none. */
    val title: String,
    /** The player and the style sheets, and what the page itself wants in the head besides its title. */
    val head: String,
    /** The element the page is in. */
    val body: String,
    /** What the page wants at the `<html>` element besides the language, its direction for one. */
    val attributes: Seq[(String, String)]
) {

  /** The document as `RemoteSettings` describes it. */
  def html: String =
    s"""<!DOCTYPE html>
       |<html lang="${escape(language)}"${attributes.map((name, value) => s""" $name="${escape(value)}"""").mkString}>
       |<head>
       |<meta charset="utf-8">
       |$viewport
       |<title>${escape(title)}</title>
       |$head
       |</head>
       |<body>
       |$body
       |</body>
       |</html>
       |""".stripMargin

  /** Unless the page has its own. */
  private def viewport: String =
    if (head.contains("""data-ui-head="meta:name=viewport"""")) "" else """<meta name="viewport" content="width=device-width, initial-scale=1">"""
}
