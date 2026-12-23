package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.remote.{RemoteDocument, RemotePages}
import com.anjunar.scalaee.remote.internal.Markup.escape
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

/** Answers every address of an application with the document around the page (docs/ARCHITECTURE.md 4.3). */
private[remote] final class DocumentServlet(pages: RemotePages) extends HttpServlet {
  private val settings = pages.settings
  private val policy   = settings.policy

  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    if (!wantsDocument(request)) response.sendError(HttpServletResponse.SC_NOT_FOUND)
    else pages.owner(request) match {
      case None        => response.sendError(HttpServletResponse.SC_FORBIDDEN)
      case Some(owner) =>
        val language = pages.language(request)
        val prefix   = request.contextPath + RemoteFilter.Prefix
        val styles   = s"$prefix/${PlayerFiles.styles.name}" +: settings.styles
        val head     = styles.map(address => s"""<link rel="stylesheet" href="${escape(address)}">""")
          .appended(s"""<script src="$prefix/${PlayerFiles.player.name}" defer></script>""").mkString("\n")
        val body =
          s"""<div data-remote="${escape(pages.start(request, owner))}"></div>
             |<noscript>${escape(settings.texts(language).noScript)}</noscript>""".stripMargin
        response.contentType = "text/html; charset=UTF-8"
        // It has a ticket of this user's. A browser may keep it to go back to, and asks before it shows it again.
        response.setHeader("Cache-Control", "private, no-cache")
        response.setHeader("Vary", "Accept-Language, Cookie")
        response.setHeader("X-Content-Type-Options", "nosniff")
        if (policy.nonEmpty) response.setHeader("Content-Security-Policy", policy)
        response.writer.write(settings.document(new RemoteDocument(request, language, settings.title, head, body)))
    }

  /** A picture that is missing, the site's icon for one, is no page. A client that does not say what it wants gets one. */
  private def wantsDocument(request: HttpServletRequest): Boolean =
    request.getHeader("Sec-Fetch-Dest").forall(Set("document", "iframe", "frame", "embed", "object", "empty"))
}
