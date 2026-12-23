package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.remote.{FileUpload, RemoteFiles, RemotePages, UploadProblem, UploadProgress, UploadedFile}
import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpServletResponse}

import java.io.{ByteArrayOutputStream, IOException, OutputStream}
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.collection.mutable
import scala.util.control.NonFatal

/** The files of one page, there and back (docs/ARCHITECTURE.md 7.5). Each has an address of the page's that nobody can
  * guess, and only the page's owner gets an answer there.
  *
  * The requests come on their own threads. What they have to say to the page is a task of the page's.
  */
private[remote] final class PageFiles(page: PageFiles.Page, pages: RemotePages, base: String) extends RemoteFiles {
  import PageFiles.*

  private val settings = pages.settings
  private val offers   = mutable.LinkedHashMap.empty[String, Offer] // all four under this object's lock
  private val kept     = mutable.LinkedHashMap.empty[UploadedFile, FileUpload]
  private var held     = 0L
  private var count    = 0
  private var isClosed = false
  private val uploads  = new ConcurrentHashMap[String, FileUpload]
  private val running  = new AtomicInteger

  /** Whether a file is on its way, which would break off with the page. */
  def isBusy: Boolean = running.get > 0 || synchronized(offers.nonEmpty)

  // --- to the user ------------------------------------------------------------------------------------------------------

  def download(name: String, contentType: String, content: Array[Byte]): Unit =
    offer(new Offer(clean(name), contentType, Some(content.length.toLong), _.write(content)))

  def download(name: String, contentType: String)(write: OutputStream => Unit): Unit =
    offer(new Offer(clean(name), contentType, None, write))

  private def offer(offer: Offer): Unit = {
    require(offer.contentType.nonEmpty && offer.contentType.forall(char => char >= ' ' && char <= '~'), "A file needs a type, of plain characters.")
    val name = RemoteRandom.name()
    synchronized {
      if (offers.size >= MostOffers) offers.remove(offers.head._1)
      offers(name) = offer
    }
    page.load(s"$base/file/${page.name}/$name")
  }

  /** The browser comes for a file. One that it has got whole is gone, and one that broke off can be asked for again. */
  def give(name: String, request: HttpServletRequest, response: HttpServletResponse): Unit =
    synchronized(offers.get(name)) match {
      case None                                    => response.sendError(HttpServletResponse.SC_NOT_FOUND)
      case Some(offer) if request.method != "GET" => response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED)
      case Some(offer) if !offer.isRunning.compareAndSet(false, true) => response.sendError(HttpServletResponse.SC_CONFLICT)
      case Some(offer) =>
        response.contentType = offer.contentType
        response.setHeader("Content-Disposition", disposition(offer.name))
        response.setHeader("X-Content-Type-Options", "nosniff")
        response.setHeader("Cache-Control", "no-store")
        offer.length.foreach(length => response.contentLength = length)
        val out = new Outlet(response.outputStream)
        try {
          offer.write(out)
          out.flush()
          synchronized { val _ = offers.remove(name) }
        } catch {
          // The user has cancelled it, or is gone.
          case _: IOException if out.isBroken => ()
          case NonFatal(error)                =>
            page.failed(error, "writing a file")
            if (response.isCommitted) throw error
            response.reset()
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR)
        } finally offer.isRunning.set(false)
    }

  // --- from the user ----------------------------------------------------------------------------------------------------

  /** What the deployment lets through. */
  def mostAtOnce: Long = pages.mostAtOnce()

  def mostOfOne: Long = math.min(settings.maxFileSize, mostAtOnce)

  /** Where the files for this component go. */
  def add(upload: FileUpload): String = {
    val name = RemoteRandom.name()
    uploads.put(name, upload)
    s"$base/upload/${page.name}/$name"
  }

  /** The component is gone, and its files with it. */
  def remove(upload: FileUpload): Unit = {
    uploads.values.remove(upload)
    synchronized(kept.collect { case (file, by) if by eq upload => file }.toSeq).foreach(discard)
  }

  private def discard(file: UploadedFile): Unit =
    try file.delete()
    catch { case error: IOException => RemoteLog.error("A file that a user has sent cannot be deleted.", error) }

  /** A file comes: its name and size in the header, its content as the body. The player leaves the content out where it is
    * too large anyway.
    */
  def take(name: String, request: HttpServletRequest, response: HttpServletResponse): Unit = {
    val upload = uploads.get(name)
    val called = request.getHeader(NameHeader).flatMap(decoded).map(clean)
    val size   = request.getHeader(SizeHeader).flatMap(_.toLongOption).filter(_ >= 0)
    if (upload == null) response.sendError(HttpServletResponse.SC_NOT_FOUND)
    else if (request.method != "POST") response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED)
    else if (called.isEmpty || size.isEmpty) response.sendError(HttpServletResponse.SC_BAD_REQUEST)
    else {
      val file = called.get
      val kind = request.contentType.getOrElse("application/octet-stream")
      if (size.get > upload.allows) refuse(upload, UploadProblem.TooLarge(file, upload.allows))
      else if (!upload.isWanted(file, kind)) passOver(request, upload, UploadProblem.NotAccepted(file))
      else if (!reserve(size.get)) passOver(request, upload, UploadProblem.TooMuch(file))
      else receive(upload, file, kind, size.get, request)
      response.status = HttpServletResponse.SC_NO_CONTENT
    }
  }

  private def refuse(upload: FileUpload, problem: UploadProblem): Unit = page.run(upload.refuse(problem))

  /** A browser that is answered while it still sends takes that for a broken connection. */
  private def passOver(request: HttpServletRequest, upload: FileUpload, problem: UploadProblem): Unit = {
    refuse(upload, problem)
    val _ = request.inputStream.transferTo(OutputStream.nullOutputStream)
  }

  private def reserve(size: Long): Boolean = synchronized {
    val fits = !isClosed && held + size <= settings.maxFilesSize && count < MostFiles
    if (fits) {
      held += size
      count += 1
    }
    fits
  }

  private def release(size: Long): Unit = synchronized {
    held -= size
    count -= 1
  }

  private def receive(upload: FileUpload, name: String, kind: String, size: Long, request: HttpServletRequest): Unit = {
    val path      = Files.createTempFile(settings.directory.getOrElse(Path.of(System.getProperty("java.io.tmpdir"))), "scala-ee-remote-", ".upload")
    val isTelling = new AtomicBoolean
    @volatile var isEnding = false
    def tell(received: Long): Unit =
      if (isTelling.compareAndSet(false, true)) page.run {
        isTelling.set(false)
        if (!isEnding) upload.tell(UploadProgress(name, received, size))
      }

    running.incrementAndGet()
    tell(0)
    val isWhole =
      try {
        val out = Files.newOutputStream(path)
        try {
          val in     = request.inputStream
          val buffer = new Array[Byte](64 * 1024)
          var got    = 0L
          var told   = System.nanoTime()
          var count  = in.read(buffer)
          while (count >= 0 && got <= size) {
            out.write(buffer, 0, count)
            got += count
            val now = System.nanoTime()
            if (now - told > TellEvery) { told = now; tell(got) }
            count = in.read(buffer)
          }
          got == size
        } finally out.close()
      } catch {
        case error: IOException =>
          RemoteLog.debug(s"A file did not come through: $error")
          false
      } finally { val _ = running.decrementAndGet() }
    isEnding = true
    val file = new UploadedFile(name, kind, size, path, released)
    val isKept = isWhole && synchronized {
      if (!isClosed) kept(file) = upload
      !isClosed
    }
    if (!isKept) {
      val _ = Files.deleteIfExists(path)
      release(size)
      refuse(upload, UploadProblem.Interrupted(name))
    } else page.run(if (uploads.containsValue(upload)) upload.take(file) else discard(file))
  }

  private def released(file: UploadedFile): Unit = synchronized { if (kept.remove(file).nonEmpty) release(file.size) }

  // --- the end ----------------------------------------------------------------------------------------------------------

  /** Files that nobody has come for. */
  def look(now: Long): Unit = synchronized { offers.filterInPlace((_, offer) => now - offer.since < OfferedFor) }

  def close(): Unit = {
    val left = synchronized {
      isClosed = true
      offers.clear()
      kept.keys.toSeq
    }
    uploads.clear()
    left.foreach(discard)
  }
}

private[remote] object PageFiles {

  /** What the files need of their page. */
  trait Page {
    def name: String

    /** Runs a task in the page's turn, if the page has not ended. */
    def run(task: => Unit): Unit

    /** The browser loads what is at this address. */
    def load(address: String): Unit

    def failed(error: Throwable, where: String): Unit
  }

  final val NameHeader = "X-Remote-File"
  final val SizeHeader = "X-Remote-Size"

  /** The files a page may offer at the same time: more are not on their way to anybody. */
  final val MostOffers = 20

  /** The files of its user's that a page has at the same time, however small they are. */
  final val MostFiles = 1000

  /** How long a file is there for a browser that does not come for it, in nanoseconds. */
  final val OfferedFor = 5L * 60 * 1000000000L

  /** Between two words about how much of a file is there. */
  final val TellEvery = 200L * 1000000L

  private final class Offer(val name: String, val contentType: String, val length: Option[Long], val write: OutputStream => Unit) {
    val since: Long              = System.nanoTime()
    val isRunning: AtomicBoolean = new AtomicBoolean // for one request at a time, since what writes it may be a long export
  }

  /** Knows whether it was the browser that broke. */
  private final class Outlet(to: OutputStream) extends OutputStream {
    var isBroken = false

    private def noting(does: => Unit): Unit =
      try does
      catch { case error: IOException => isBroken = true; throw error }

    override def write(byte: Int): Unit                                    = noting(to.write(byte))
    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit = noting(to.write(bytes, offset, length))
    override def flush(): Unit                                             = noting(to.flush())
  }

  private def decoded(name: String): Option[String] =
    // The browser writes a space as %20 and leaves a plus as it is.
    try Some(URLDecoder.decode(name.replace("+", "%2B"), UTF_8))
    catch { case _: IllegalArgumentException => None }

  /** A name without a directory and without what a file system or a header would take for something else. */
  def clean(name: String): String = {
    val last = name.substring(math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
    val kept = last.filterNot(char => char.isControl || "\"*:<>?|".indexOf(char.toInt) >= 0 || isTurn(char)).trim
    val name1 = if (kept.length <= 200) kept else kept.take(150) + kept.takeRight(50)
    if (name1.isEmpty || name1.forall(_ == '.')) "file" else name1
  }

  /** The characters that turn the direction of a text: `invoice<turn>fdp.exe` would look like a PDF. */
  private def isTurn(char: Char): Boolean = (char >= '\u202a' && char <= '\u202e') || (char >= '\u2066' && char <= '\u2069') || char == '\u200e' || char == '\u200f'

  /** For all browsers the name in UTF-8 (RFC 6266), and one in plain characters for what else reads it. */
  def disposition(name: String): String = {
    val plain = name.map(char => if (char >= ' ' && char <= '~' && char != '%' && char != ';') char else '_')
    val out   = new ByteArrayOutputStream
    name.getBytes(UTF_8).foreach { byte =>
      val char = byte & 0xff
      if (char < 128 && (char.toChar.isLetterOrDigit || "-._~!#$&+^`|".indexOf(char) >= 0)) out.write(char)
      else out.writeBytes("%%%02X".format(char).getBytes(UTF_8))
    }
    s"attachment; filename=\"$plain\"; filename*=UTF-8''${out.toString(UTF_8)}"
  }
}
