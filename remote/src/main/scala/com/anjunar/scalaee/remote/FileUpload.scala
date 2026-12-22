package com.anjunar.scalaee.remote

import com.anjunar.scalaee.property.{Property, ReadOnlyProperty, Subscription}
import com.anjunar.scalaee.remote.internal.PageFiles
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.ElementComponent

import scala.util.control.NonFatal

/** The browser's field for files, `<input type="file">`, whose files come to the page (docs/ARCHITECTURE.md 7.5):
  *
  * {{{
  * fileUpload(file => customers.read(file.inputStream)) {
  *   accept(".csv", "text/csv")
  *   maxSize(2 * 1024 * 1024)
  * }
  * }}}
  *
  * They are sent as soon as the user has chosen them, one after the other, and the field is empty again. For each of them
  * `received` runs in the page's turn, when the whole file is there.
  */
final class FileUpload private[remote] (received: UploadedFile => Unit) extends ElementComponent {
  val tagName: String = "input"

  // The requests that bring the files read these, on their own threads.
  @volatile private var kinds             = Seq.empty[String]
  @volatile private var most              = 0L
  private var files: PageFiles | Null     = null
  private val current                     = Property(Option.empty[UploadProgress])
  private val last                        = Property(Option.empty[UploadProblem])

  /** The file that is on its way, if one is. */
  def progress: ReadOnlyProperty[Option[UploadProgress]] = current

  /** Why the last file has not come, until the next one begins. */
  def problem: ReadOnlyProperty[Option[UploadProblem]] = last

  /** The kinds of files it takes, as the attribute `accept` has them: `.csv`, `application/pdf`, `image/<any>`. A file that
    * by its name and type is none of them is refused; that says nothing about what is in it.
    */
  def accept(kinds: String*): Unit = {
    this.kinds = kinds
    setAttribute("accept", kinds.mkString(","))
  }

  /** The user may choose several files at once. */
  def multiple(): Unit = setAttribute("multiple", "")

  /** The bytes a file may have, `RemoteSettings.maxFileSize` otherwise. More than the deployment's `maxEntitySize` does not
    * come through in any case.
    */
  def maxSize(bytes: Long): Unit = {
    require(bytes > 0, "A file has to be allowed one byte at least.")
    most = if (files == null) bytes else math.min(bytes, files.nn.mostAtOnce)
    setAttribute(FileUpload.Most, most.toString)
  }

  override def compose(): Unit = {
    val files = RemoteFiles.current(using this) match {
      case files: PageFiles => files
      case _                => throw new IllegalStateException("Files come only to a page that runs on the server.")
    }
    this.files = files
    setAttribute("type", "file")
    maxSize(files.mostOfOne)
    setAttribute(FileUpload.To, files.add(this))
    own(Subscription.onClose(files.remove(this)))
  }

  // --- what the requests say, the first two on their threads and the others in the page's turn ------------------------------

  private[remote] def allows: Long = most

  private[remote] def isWanted(name: String, contentType: String): Boolean = {
    val kind = contentType.takeWhile(_ != ';').trim.toLowerCase
    kinds.isEmpty || kinds.map(_.trim.toLowerCase).exists { wanted =>
      if (wanted.startsWith(".")) name.toLowerCase.endsWith(wanted)
      else if (wanted.endsWith("/*")) kind.startsWith(wanted.dropRight(1))
      else kind == wanted
    }
  }

  private[remote] def tell(progress: UploadProgress): Unit = {
    last.set(None)
    current.set(Some(progress))
  }

  private[remote] def refuse(problem: UploadProblem): Unit = {
    current.set(None)
    last.set(Some(problem))
  }

  private[remote] def take(file: UploadedFile): Unit = {
    current.set(None)
    try received(file)
    catch { case NonFatal(error) => environment.errors.handle(error, "taking a file") }
  }
}

object FileUpload {
  private[remote] final val To   = "data-remote-upload"
  private[remote] final val Most = "data-remote-most"

  def fileUpload(received: UploadedFile => Unit)(body: FileUpload ?=> Unit = {})(using AbstractComponent): FileUpload =
    DslLayer.child(new FileUpload(received)) { body }

  def accept(kinds: String*)(using upload: FileUpload): Unit = upload.accept(kinds*)
  def multiple()(using upload: FileUpload): Unit             = upload.multiple()
  def maxSize(bytes: Long)(using upload: FileUpload): Unit   = upload.maxSize(bytes)
}
