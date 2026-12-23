package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.remote.{IslandCode, PageRequest, Remote, RemoteFiles, RemotePages, Waking}
import com.anjunar.scalaee.servlet.http.HttpServletRequest
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiErrorHandler}
import com.anjunar.scalaee.ui.document.DocumentRender
import com.anjunar.scalaee.ui.forms.FormMemory
import com.anjunar.scalaee.ui.memory.PageMemory
import com.anjunar.scalaee.ui.router.Router

import java.util.concurrent.atomic.AtomicInteger

/** A page as its browser gets it first: written once, in the request that asks for it and by whoever asks
  * (docs/ARCHITECTURE.md 4.5). It is the component of the page itself, in the same scope and with the same around it, and
  * it is over before the browser has it. What only the browser knows of itself is not known yet.
  */
private[remote] final class PageDocument(pages: RemotePages, owner: Owner, request: HttpServletRequest, address: String, language: String) extends PageHost {
  private val settings = pages.settings
  private val open     = new AtomicInteger
  private var statuses = List.empty[PageDocument.Said] // the last first

  def keepOpen(): Subscription = {
    open.incrementAndGet()
    Subscription.onClose { val _ = open.decrementAndGet() }
  }

  /** The render waits for it itself (`PendingWork`). */
  def work(): Subscription = Subscription.empty

  def status(code: Int): Subscription = {
    val said = new PageDocument.Said(code)
    statuses ::= said
    Subscription.onClose { statuses = statuses.filterNot(_ eq said) }
  }

  private val page =
    new PageRequest(address, language, "", 0, 0, owner.user, request.getSession(false), new PageHttpRequest(new PageHttpRequest.Arrival(request), address))

  private val errors: UiErrorHandler = (error, where) =>
    if (settings.errors.isEmpty) RemoteLog.error(s"$this: $where failed.", error) else settings.errors.get.handle(error, where)

  override def toString: String = s"The document ${PageRequest.path(address)} of the application '${settings.name}'"

  /** The page, or nothing if it cannot be built. Then the log says why. */
  def write(): Option[DocumentRender.Written[PageDocument.Seen]] = {
    val scope = settings.scopes.arrive(request)(page)
    val files = new PageFiles(PageDocument.NoFiles, pages, "")
    try
      Some(new DocumentRender(settings.i18n(page), errors, scope.environment).write(settings.documentWithin) {
        val content = pages.content(page)
        scope.provide(content)
        RemoteFiles.FilesContext.provide(files)(using content)
        Remote.PageContext.provide(this)(using content)
        IslandCode.Served.provide(IslandCode.around(request.contextPath, settings.islands))(using content)
        PageMemory.context.provide(new PageMemory(Nil))(using content)
        FormMemory.context.provide(pages.forms)(using content)
        content
      }(look)(scope.close()))
    catch {
      case error: Exception =>
        errors.handle(error, "writing the page")
        None
    } finally files.close()
  }

  private def look(page: AbstractComponent): PageDocument.Seen = {
    val status = statuses.headOption.map(_.code)
      .orElse(DocumentRender.find(page) { case router: Router => router.responseStatus.get }.find(_ != 200))
      .getOrElse(200)
    val chosen = if (open.get > 0) Waking.AtOnce else settings.waking(this.page)
    new PageDocument.Seen(status, if (owner.user.isEmpty) pages.underLoad(chosen) else chosen)
  }
}

private[remote] object PageDocument {
  private final class Said(val code: Int)

  /** What a page has said besides what it shows.
    *
    * @param status what the server answers
    * @param waking when it comes alive
    */
  final class Seen(val status: Int, val waking: Waking)

  /** Nobody is there to load a file yet. One that the user chooses waits for the page. */
  private object NoFiles extends PageFiles.Page {
    def name: String                                  = "document"
    def run(task: => Unit): Unit                      = ()
    def load(address: String): Unit                   = ()
    def failed(error: Throwable, where: String): Unit = RemoteLog.error(s"$where failed in a document.", error)
  }
}
