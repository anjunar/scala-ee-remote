package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.ui.browser.Engine
import com.anjunar.scalaee.ui.component.AbstractComponent

import java.io.{ByteArrayOutputStream, OutputStream}
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.DurationInt
import scala.util.control.NonFatal

/** The files of the pages of `ui`, there and back (docs/ARCHITECTURE.md 16.11): they go by HTTP beside a page's connection,
  * which stays free. A servlet of the deployment's, at the address that the settings name:
  *
  * {{{
  * val ui    = new RemoteUi(page, RemoteSettings.default.withFiles("/files"))
  * val files = new RemoteFiles(ui)
  *
  * info.addServlet(Servlets.servlet("files", files).addMapping(files.mapping))
  * }}}
  *
  * Each file has an address of its own that nobody can guess, and it answers only the caller whose page it is of.
  */
final class RemoteFiles(ui: RemoteUi) extends HttpServlet {

  /** What a deployment at the root of its server maps to it: everything below the settings' path. */
  def mapping: String = s"${ui.settings.files}/*"

  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = find(request) match {
    case Some(offer: RemoteFiles.Offer) => offer.give(response)
    case _                              => response.sendError(HttpServletResponse.SC_NOT_FOUND)
  }

  override protected def doPost(request: HttpServletRequest, response: HttpServletResponse): Unit = find(request) match {
    case Some(upload: FileUpload) => response.status = upload.receive(request)
    case _                        => response.sendError(HttpServletResponse.SC_NOT_FOUND)
  }

  // Nothing but a browser that loads the file should have it written.
  override protected def doHead(request: HttpServletRequest, response: HttpServletResponse): Unit =
    response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED)

  private def find(request: HttpServletRequest): Option[Any] =
    ui.sharedAs(request.pathInfo.fold("")(_.drop(1))).filter(_.page.isFor(request.getSession(false))).map(_.what)
}

object RemoteFiles {

  /** The browser of `component`'s page saves a file, and the page stays as it is:
    *
    * {{{
    * onClick(_ => RemoteFiles.download("customers.csv", "text/csv; charset=utf-8")(out => customers.writeCsv(out)))
    * }}}
    *
    * `write` runs when the browser asks for the file, in that request: not in a turn of the page, whose properties and
    * components are not its to touch. A browser may ask again for a file that broke off, for five minutes and as long as the page
    * lives.
    */
  def download(name: String, contentType: String)(write: OutputStream => Unit)(using component: AbstractComponent): Unit = {
    val page          = RemotePage.of(component).getOrElse(throw new IllegalStateException("Only a page that a browser shows can give a file to it."))
    val (address, at) = page.share(new Offer(cleaned(name), contentType, write, error => page.failed(error, s"the file $name")))
    val _             = Engine.after(5.minutes)(at.close())
    page.load(address)
  }

  private final class Offer(name: String, contentType: String, write: OutputStream => Unit, failed: Throwable => Unit) {
    def give(response: HttpServletResponse): Unit = {
      response.contentType = contentType
      response.setHeader("Content-Disposition", disposition(name))
      response.setHeader("X-Content-Type-Options", "nosniff")
      response.setHeader("Cache-Control", "no-store")
      try write(response.outputStream)
      catch {
        case NonFatal(error) if !response.isCommitted =>
          failed(error)
          response.reset()
          response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
      }
    }
  }

  /** A name without a directory, and without what a file system or a header would take for something else. */
  private[remote] def cleaned(name: String): String = {
    val last = name.substring(math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
    val kept = last.filterNot(char => char.isControl || "\"*:<>?|".indexOf(char.toInt) >= 0 || turnsText(char)).trim.take(200)
    if (kept.forall(_ == '.')) "file" else kept
  }

  /** The characters that turn the direction of a text: `invoice<turn>fdp.exe` would look like a PDF. */
  private def turnsText(char: Char): Boolean =
    char >= '\u202a' && char <= '\u202e' || char >= '\u2066' && char <= '\u2069' || char == '\u200e' || char == '\u200f'

  /** The name in UTF-8 for browsers (RFC 6266), and in plain characters for what else reads it. */
  private[remote] def disposition(name: String): String = {
    val plain = name.map(char => if (char >= ' ' && char <= '~' && char != '%' && char != ';') char else '_')
    val coded = new ByteArrayOutputStream
    name.getBytes(UTF_8).foreach { byte =>
      val char = byte & 0xff
      if (char < 128 && (char.toChar.isLetterOrDigit || "-._~!#$&+^`|".indexOf(char) >= 0)) coded.write(char)
      else coded.writeBytes("%%%02X".format(char).getBytes(UTF_8))
    }
    s"""attachment; filename="$plain"; filename*=UTF-8''${coded.toString(UTF_8)}"""
  }
}
