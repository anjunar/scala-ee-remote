package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.remote.{RemoteDocument, RemotePages, Waking}
import com.anjunar.scalaee.remote.internal.Markup.escape
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.ui.document.DocumentRender
import com.anjunar.scalaee.ui.remote.LivePage

import scala.concurrent.duration.Duration

/** Answers every address of an application with its document (docs/ARCHITECTURE.md 4.3): the page as HTML, with the status
  * that it says, and the player, which gives it life.
  */
private[remote] final class DocumentServlet(pages: RemotePages) extends HttpServlet {
  private val settings = pages.settings
  private val policy   = settings.policy

  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = {
    val address = LivePage.written(request.requestURI + request.queryString.fold("")("?" + _))
    if (!wantsDocument(request) || !LivePage.isAddress(address)) response.sendError(HttpServletResponse.SC_NOT_FOUND)
    else pages.owner(request) match {
      case None        => response.sendError(HttpServletResponse.SC_FORBIDDEN)
      case Some(owner) => answer(address, owner, request, response)
    }
  }

  private def answer(address: String, owner: Owner, request: HttpServletRequest, response: HttpServletResponse): Unit = {
    val language = pages.language(request)
    val page     = if (settings.htmlFirst) new PageDocument(pages, owner, request, address, language).write() else None
    val prefix   = request.contextPath + RemoteFilter.Prefix
    val entries  = page.fold(Nil)(_.entries)
    val title    = entries.find(_.tagName == "title").flatMap(_.text).getOrElse(settings.title)
    val styles   = page.fold("")(_.styles)

    // The player comes before the programs of the islands, which find the islands' properties then.
    val head = (s"$prefix/${PlayerFiles.styles.name}" +: settings.styles).map(address => s"""<link rel="stylesheet" href="${escape(address)}">""")
      .appendedAll(Option.when(styles.nonEmpty)(s"<style>$styles</style>"))
      .appended(s"""<script src="$prefix/${PlayerFiles.player.name}" defer></script>""")
      .appendedAll(entries.filter(entry => entry.tagName != "title" && entry.key != "meta:charset").map(DocumentRender.html))
      .mkString("\n")

    val attributes = page.fold(Nil)(_.attributes)
    val waking     = page.fold(Waking.AtOnce)(_.seen.waking)
    val start      = pages.start(request, owner, waking, (Seq("language" -> language) ++ page.map("length" -> _.length) ++
      Option.when(title != settings.title)("title" -> settings.title) ++ Option.when(attributes.nonEmpty)("attributes" -> attributes.map(_._1).mkString(" ")))*)
    val shown = page.fold("")(written => s"<div data-remote-served>${written.html}</div>")
    // Who has no scripts can read the page. It says so only where there is something to do in it.
    val hint  = if (page.forall(_.listens)) s"\n<noscript>${escape(settings.texts(language).noScript)}</noscript>" else ""
    val body  = s"""<div data-remote="${escape(start)}">$shown</div>$hint"""

    // The page that opens next may do better than its document.
    val status = if (page.nonEmpty) (if (page.get.isThere) page.get.seen.status else HttpServletResponse.SC_SERVICE_UNAVAILABLE)
      else if (settings.htmlFirst) HttpServletResponse.SC_INTERNAL_SERVER_ERROR
      else HttpServletResponse.SC_OK
    response.status = status
    if (status == HttpServletResponse.SC_SERVICE_UNAVAILABLE) response.setHeader("Retry-After", "60")
    response.contentType = "text/html; charset=UTF-8"
    // One with a ticket or for somebody is theirs. A browser may keep it to go back to, and asks before it shows it again.
    // What a crawler gets is for crawlers.
    val isForAll = settings.cacheFor > Duration.Zero && status == HttpServletResponse.SC_OK && owner.user.isEmpty && request.getSession(false).isEmpty &&
      (waking == Waking.OnSign || waking == Waking.OnTouch)
    response.setHeader("Cache-Control", if (isForAll) s"public, max-age=${settings.cacheFor.toSeconds}" else "private, no-cache")
    // A page may look different on a telephone.
    response.setHeader("Vary", if (isForAll) "Accept-Language, Cookie, User-Agent" else "Accept-Language, Cookie")
    response.setHeader("X-Content-Type-Options", "nosniff")
    if (policy.nonEmpty) response.setHeader("Content-Security-Policy", if (styles.isEmpty) policy else ContentPolicy.withStyle(policy, styles))
    response.writer.write(settings.document(new RemoteDocument(
      request, attributes.find(_._1 == "lang").fold(language)(_._2), title, head, body, attributes.filter(_._1 != "lang")
    )))
  }

  /** A picture that is missing, the site's icon for one, is no page. A client that does not say what it wants gets one. */
  private def wantsDocument(request: HttpServletRequest): Boolean =
    request.getHeader("Sec-Fetch-Dest").forall(Set("document", "iframe", "frame", "embed", "object", "empty"))
}
