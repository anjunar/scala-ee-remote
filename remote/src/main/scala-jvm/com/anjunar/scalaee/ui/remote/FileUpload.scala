package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.{Property, ReadOnlyProperty}
import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.ElementComponent
import com.anjunar.scalaee.ui.html.EventDsl.on

import java.io.{IOException, InputStream, OutputStream}
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.atomic.AtomicBoolean
import scala.util.control.NonFatal

/** The browser's field for files, `<input type="file">`, whose files come to the page (docs/ARCHITECTURE.md 16.11):
  *
  * {{{
  * fileUpload(file => customers.read(file.inputStream)) {
  *   accept(".csv", "text/csv")
  *   maxSize(2 * 1024 * 1024)
  * }
  * }}}
  *
  * They are sent as soon as the user has chosen them, one after the other. For each of them `received` runs in a turn of the page's, like
  * the body of `RemoteUi.later`: it may wait for a database. The file is gone when it returns, unless it was moved away.
  *
  * The deployment has a limit of its own, `maxEntitySize`, which has to let the files through.
  */
final class FileUpload private[remote] (received: UploadedFile => Unit) extends ElementComponent {
  val tagName: String = "input"

  // The requests that bring the files read these on threads of their own.
  @volatile private var kinds = Seq.empty[String]
  @volatile private var most  = 10L * 1024 * 1024
  private val isBusy          = new AtomicBoolean
  // A file may still be on its way when the field is no part of the page any more.
  @volatile private var here: UiEnvironment | Null = null

  private val current = Property(Option.empty[UploadProgress])
  private val last    = Property(Option.empty[UploadProblem])

  /** The file that is on its way, if one is. */
  def progress: ReadOnlyProperty[Option[UploadProgress]] = current

  /** Why the last file has not come, until the next one begins. */
  def problem: ReadOnlyProperty[Option[UploadProblem]] = last

  /** The kinds of files it takes, as the attribute `accept` has them: `.csv`, `application/pdf`, `image/<any>`. It goes by the name and the type
    * that the browser says, and tells nothing about what is in a file: whoever reads it finds out.
    */
  def accept(kinds: String*): Unit = {
    this.kinds = kinds
    setAttribute("accept", kinds.mkString(","))
  }

  /** The user may choose several files at once. */
  def multiple(): Unit = setAttribute("multiple", "")

  /** How many bytes a file may have: 10 MB if nothing is said. */
  def maxSize(bytes: Long): Unit = {
    most = bytes
    setAttribute(FileUpload.Most, bytes.toString)
  }

  override def compose(): Unit = DslLayer.render(this) {
    setAttribute("type", "file")
    maxSize(most)
    here = environment
    RemotePage.of(this).foreach { page =>
      val (address, at) = page.share(this)
      own(at)
      setAttribute(FileUpload.To, address)
    }
    on(FileUpload.Lost)(event => fail(UploadProblem.Interrupted(RemoteFiles.cleaned(event.detail))))
  }

  private def fail(problem: UploadProblem): Unit = {
    current.set(None)
    last.set(Some(problem))
  }

  // ------------------------------------------------------------------------------------------------- in a file's request

  /** Takes the file that the request brings, and answers the status for it. */
  private[remote] def receive(request: HttpServletRequest): Int = {
    val name = RemoteFiles.cleaned(FileUpload.decoded(request.getHeader("X-File-Name").getOrElse("")))
    val kind = request.contentType.getOrElse("application/octet-stream")
    val size = request.getHeader("X-File-Size").flatMap(_.toLongOption).getOrElse(-1L)

    // A browser that is answered while it still sends takes that for a broken connection.
    def refuse(problem: UploadProblem, status: Int): Int = {
      inTurn(fail(problem))
      request.inputStream.transferTo(OutputStream.nullOutputStream)
      status
    }
    if (size < 0) HttpServletResponse.SC_BAD_REQUEST
    // The program sends the next file when this one is here.
    else if (!isBusy.compareAndSet(false, true)) HttpServletResponse.SC_CONFLICT
    else
      try
        if (size > most) refuse(UploadProblem.TooLarge(name, most), HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE)
        else if (!isWanted(name, kind) || isOff) refuse(UploadProblem.NotAccepted(name), HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE)
        else {
          val path = Files.createTempFile("scala-ee-remote-", ".upload")
          if (isWhole(request.inputStream, path, size, got => inTurn { last.set(None); current.set(Some(UploadProgress(name, got, size))) })) {
            inTurn({ current.set(None); received(new UploadedFile(name, kind, size, path)) }, Files.deleteIfExists(path))
            HttpServletResponse.SC_NO_CONTENT
          } else {
            Files.deleteIfExists(path)
            inTurn(fail(UploadProblem.Interrupted(name)))
            HttpServletResponse.SC_BAD_REQUEST
          }
        }
      finally isBusy.set(false)
  }

  /** The browser lets nobody choose a file then. */
  private def isOff: Boolean = here.nn.dispatcher.turn {
    !isDisposed && (host match { case element: RemoteElement => element.isDisabled; case _ => false })
  }

  private def isWanted(name: String, contentType: String): Boolean = {
    val kind = contentType.takeWhile(_ != ';').trim.toLowerCase
    kinds.isEmpty || kinds.map(_.trim.toLowerCase).exists { wanted =>
      if (wanted.startsWith(".")) name.toLowerCase.endsWith(wanted)
      else if (wanted.endsWith("/*")) kind.startsWith(wanted.dropRight(1))
      else kind == wanted
    }
  }

  private def isWhole(in: InputStream, to: Path, size: Long, tell: Long => Unit): Boolean =
    try {
      val out    = Files.newOutputStream(to)
      val buffer = new Array[Byte](64 * 1024)
      var got    = 0L
      var told   = 0L
      try {
        var count = in.read(buffer)
        while (count >= 0 && got <= size) {
          out.write(buffer, 0, count)
          got += count
          if (System.nanoTime() - told > FileUpload.TellEvery) { told = System.nanoTime(); tell(got) }
          count = in.read(buffer)
        }
      } finally out.close()
      got == size
    } catch { case _: IOException => false }

  /** Runs `body` as `RemoteUi.later` does, and `finish` also where the page has ended by then. */
  private def inTurn(body: => Unit, finish: => Unit = ()): Unit = {
    val environment = here.nn
    environment.dispatcher.execute { () =>
      try if (!isDisposed) body
      catch { case NonFatal(error) => environment.errors.handle(error, "a file of the user's") }
      finally finish
    }
  }
}

object FileUpload {
  // What the browser's program reads: where the files of the field go, how large one may be, and the event that says that one did not
  // reach the server.
  private final val To        = "data-ui-upload"
  private final val Most      = "data-ui-most"
  private final val Lost      = "ui-upload-lost"
  private final val TellEvery = 200_000_000L

  def fileUpload(received: UploadedFile => Unit)(body: FileUpload ?=> Unit = {})(using AbstractComponent): FileUpload =
    DslLayer.child(new FileUpload(received)) { body }

  def accept(kinds: String*)(using upload: FileUpload): Unit = upload.accept(kinds*)
  def multiple()(using upload: FileUpload): Unit             = upload.multiple()
  def maxSize(bytes: Long)(using upload: FileUpload): Unit   = upload.maxSize(bytes)

  private def decoded(name: String): String =
    try URLDecoder.decode(name.replace("+", "%2B"), UTF_8)
    catch { case _: IllegalArgumentException => "" }
}

/** A file that a user has sent. Its name has no directory and nothing that a file system would mind, and its type is what the browser
  * thinks of it. It lies at `path` until the handler that got it returns.
  */
final class UploadedFile private[remote] (val name: String, val contentType: String, val size: Long, val path: Path) {
  def inputStream: InputStream  = Files.newInputStream(path)
  def bytes: Array[Byte]        = Files.readAllBytes(path)
  override def toString: String = s"$name ($contentType, $size bytes)"
}

final case class UploadProgress(name: String, received: Long, size: Long)

enum UploadProblem {
  def name: String

  /** The file has more bytes than `most`. */
  case TooLarge(name: String, most: Long)

  /** The file is of none of the kinds that the field takes, or the field is disabled. */
  case NotAccepted(name: String)

  /** Not all of the file has reached the server. */
  case Interrupted(name: String)
}
