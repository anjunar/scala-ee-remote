package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.servlet.{ReadListener, ServletInputStream, ServletOutputStream, WriteListener}
import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent, UiEnvironment}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.Button.button
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.EventDsl.onClick
import com.anjunar.scalaee.ui.html.PropertyDsl.setProperty
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.remote.FileUpload.{accept, fileUpload, maxSize}
import com.anjunar.scalaee.ui.ssr.UiServer
import org.scalatest.funsuite.AsyncFunSuite

import java.io.{ByteArrayOutputStream, IOException}
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.concurrent.CountDownLatch
import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}

/** What the servlet does with a file that a page gives or gets (16.11), without a server around it. */
class RemoteFilesSpec extends AsyncFunSuite {
  import TestBrowser.until

  override implicit def executionContext: ExecutionContext = ExecutionContext.global

  private final class Block(body: AbstractComponent ?=> Unit) extends AbstractCustomComponent {
    override def compose(): Unit = DslLayer.render(this)(body(using this))
  }
  private def page(settings: RemoteSettings = RemoteSettings.default.withFiles("/files"))(body: AbstractComponent ?=> Unit): RemoteUi =
    new RemoteUi(_ => new Block(body), settings)

  /** What is asked of a request here, and what it brings: `null` breaks it off. */
  private def request(verb: String, address: String, headers: Map[String, String] = Map.empty, parts: Seq[() => Array[Byte] | Null] = Nil): HttpServletRequest = {
    val left  = mutable.Queue.from(parts)
    val input = new ServletInputStream {
      def read(): Int                                         = throw new UnsupportedOperationException
      override def read(to: Array[Byte], from: Int, most: Int): Int =
        if (left.isEmpty) -1
        else left.dequeue()() match {
          case null               => throw new IOException("broken off")
          case bytes: Array[Byte] => bytes.copyToArray(to, from, most)
        }
      def isFinished: Boolean                                 = left.isEmpty
      def isReady: Boolean                                    = true
      def setReadListener(listener: ReadListener): Unit       = ()
    }
    proxy[HttpServletRequest] {
      case ("method", _)               => verb
      case ("pathInfo", _)             => Some(address.stripPrefix("/files"))
      case ("getSession", _)           => None
      case ("contentType", _)          => headers.get("Content-Type")
      case ("getHeader", Seq(name))    => headers.get(name.toString)
      case ("inputStream", _)          => input
    }
  }

  private final class Answer {
    var status                                = 200
    val headers: mutable.Map[String, String] = mutable.Map.empty
    val body                                  = new ByteArrayOutputStream
    private val output                        = new ServletOutputStream {
      def write(byte: Int): Unit                          = body.write(byte)
      def isReady: Boolean                                = true
      def setWriteListener(listener: WriteListener): Unit = ()
    }
    val response: HttpServletResponse = proxy[HttpServletResponse] {
      case ("status_$eq" | "sendError", Seq(code, _*)) => status = code.asInstanceOf[Int]
      case ("contentType_$eq", Seq(kind))              => headers("Content-Type") = kind.toString
      case ("setHeader", Seq(name, value))             => headers(name.toString) = value.toString
      case ("outputStream", _)                         => output
      case ("isCommitted", _)                          => false
      case ("reset", _)                                => headers.clear(); body.reset()
    }
  }

  private def proxy[T](answer: PartialFunction[(String, Seq[Any]), Any])(using kind: scala.reflect.ClassTag[T]): T =
    Proxy.newProxyInstance(getClass.getClassLoader, Array(kind.runtimeClass), { (_, method, arguments) =>
      answer((method.getName, if (arguments == null) Nil else arguments.toSeq)) match {
        case () => null
        case other => other.asInstanceOf[AnyRef]
      }
    }).asInstanceOf[T]

  private def ask(ui: RemoteUi, request: HttpServletRequest): Answer = {
    val answer = new Answer
    new RemoteFiles(ui).service(request, answer.response)
    answer
  }

  private def send(ui: RemoteUi, browser: TestBrowser, name: String, size: Long, kind: String = "text/plain")(parts: (() => Array[Byte] | Null)*): Int =
    ask(ui, request("POST", browser.mirror.find("input").head.attributes("data-ui-upload"), Map("X-File-Name" -> name, "X-File-Size" -> size.toString, "Content-Type" -> kind), parts)).status

  private def bytes(text: String): () => Array[Byte] = () => text.getBytes(UTF_8)

  test("a file comes in a turn of the page, which hears how far it is, and is gone afterwards") {
    val told           = mutable.ArrayBuffer.empty[Option[UploadProgress]]
    var got            = ""
    var at: Path | Null = null
    val ui             = page() {
      val upload = fileUpload { file => got = s"${file.name}: ${new String(file.bytes, UTF_8)}"; at = file.path }()
      upload.own(upload.progress.observe(told += _))
    }
    val browser = new TestBrowser(ui)
    for {
      _ <- until(browser.read().trees > 0)
      _  = assert(send(ui, browser, "..%2Fa+b%20%C3%A4.txt", 6)(bytes("one"), () => { Thread.sleep(210); "two".getBytes(UTF_8) }) == 204)
      _ <- until(at != null && !Files.exists(at.nn))
    } yield {
      assert(got == "a+b \u00e4.txt: onetwo")
      assert(told.toSeq == Seq(None, Some(UploadProgress("a+b \u00e4.txt", 3, 6)), Some(UploadProgress("a+b \u00e4.txt", 6, 6)), None))
    }
  }

  test("what does not come whole, or is not wanted, is a problem and no file") {
    var files          = 0
    var upload: FileUpload | Null = null
    val ui             = page() { upload = fileUpload(_ => files += 1) { accept("image/*", ".TXT"); maxSize(10) } }
    val browser        = new TestBrowser(ui)
    def problem: Option[UploadProblem] = upload.nn.problem.get
    for {
      _ <- until(browser.read().trees > 0)
      _  = assert(send(ui, browser, "a.txt", 6)(bytes("one"), () => null) == 400)
      _ <- until(problem.contains(UploadProblem.Interrupted("a.txt")))
      _  = assert(send(ui, browser, "b.txt", 6)(bytes("one")) == 400)
      _ <- until(problem.contains(UploadProblem.Interrupted("b.txt")))
      _  = assert(send(ui, browser, "c.txt", 6)(bytes("one"), bytes("two"), bytes("more")) == 400)
      _ <- until(problem.contains(UploadProblem.Interrupted("c.txt")))
      _  = assert(send(ui, browser, "d.txt", 11)() == 413)
      _ <- until(problem.contains(UploadProblem.TooLarge("d.txt", 10)))
      _  = assert(send(ui, browser, "e.csv", 1)(bytes("e")) == 415)
      _ <- until(problem.contains(UploadProblem.NotAccepted("e.csv")))
      _  = assert(files == 0)
      _  = assert(send(ui, browser, "f", 1, "image/png")(bytes("f")) == 204)
      _ <- until(files == 1)
    } yield assert(problem.isEmpty && upload.nn.progress.get.isEmpty)
  }

  test("a field that is disabled takes no file") {
    var files                     = 0
    var upload: FileUpload | Null = null
    val ui                        = page() { upload = fileUpload(_ => files += 1) { setProperty("disabled", true) } }
    val browser                   = new TestBrowser(ui)
    for {
      _ <- until(browser.read().trees > 0)
      _  = assert(send(ui, browser, "a.txt", 1)(bytes("a")) == 415)
      _ <- until(upload.nn.problem.get.contains(UploadProblem.NotAccepted("a.txt")))
    } yield assert(files == 0)
  }

  test("a file that is there after its page is deleted, and another one waits for the first") {
    var files      = 0
    val ui         = page()(fileUpload(_ => files += 1)())
    val browser    = new TestBrowser(ui)
    val (begun, on) = (new CountDownLatch(1), new CountDownLatch(1))
    val before     = left()
    for {
      _      <- until(browser.read().trees > 0)
      first   = Future(send(ui, browser, "a", 3)(() => { begun.countDown(); on.await(); "one".getBytes(UTF_8) }))
      _       = begun.await()
      _       = assert(send(ui, browser, "b", 3)(bytes("two")) == 409)
      address = browser.mirror.find("input").head.attributes("data-ui-upload")
      _       = ui.end(_ => true)
      _      <- until(ask(ui, request("POST", address)).status == 404)
      _       = on.countDown()
      status <- first
      _      <- until(left() == before)
    } yield assert(status == 204 && files == 0)
  }

  private def left(): Int = {
    val all = Files.list(Path.of(System.getProperty("java.io.tmpdir")))
    try all.filter(_.getFileName.toString.startsWith("scala-ee-remote-")).count.toInt finally all.close()
  }

  test("a download is written when it is asked for, as often as it is, and a failure is an error and no file") {
    var times  = 0
    val errors = mutable.ArrayBuffer.empty[String]
    val ui     = page(RemoteSettings.default.withFiles("/files/").withEnvironment(_ => new UiEnvironment(UiServer.environment().dispatcher, (error, _) => errors += error.getMessage))) {
      button("give")(onClick(_ => RemoteFiles.download("../in \"\u00e4\".txt", "text/plain") { out => times += 1; out.write(s"no. $times".getBytes(UTF_8)) }))
      button("fail")(onClick(_ => RemoteFiles.download("b", "text/plain") { out => out.write(1); throw new IOException("no more") }))
    }
    val browser = new TestBrowser(ui)
    def address = browser.mirror.commands.filter(_.head == "d").map(_(1).toString).last
    for {
      _ <- until(browser.read().trees > 0)
      _  = browser.click(browser.mirror.find("button").head)
      _ <- until(browser.read().mirror.commands.exists(_.head == "d"))
      _  = assert(times == 0 && address.startsWith("/files/"))
      one = ask(ui, request("GET", address))
      two = ask(ui, request("GET", address))
      _   = assert(one.body.toString(UTF_8) == "no. 1" && two.body.toString(UTF_8) == "no. 2")
      _   = assert(one.headers("Content-Disposition") == "attachment; filename=\"in _.txt\"; filename*=UTF-8''in%20%C3%A4.txt")
      _   = assert(ask(ui, request("HEAD", address)).status == 405)
      _   = assert(ask(ui, request("GET", "/files/other")).status == 404 && ask(ui, request("GET", "/files")).status == 404)
      _   = browser.click(browser.mirror.find("button").last)
      _  <- until(browser.read().mirror.commands.count(_.head == "d") == 2)
      bad = ask(ui, request("GET", address))
    } yield {
      assert(bad.status == 500 && bad.body.size == 0 && !bad.headers.contains("Content-Disposition"))
      assert(errors.toSeq == Seq("no more"))
    }
  }

  test("a name is a file's, whatever was sent as one") {
    val names = Seq("a.txt", "C:\\dir\\b.txt", "/etc/passwd", "..", "", "x\u0000y\n", "invoice\u202efdp.exe", "a:b?.txt")
    assert(names.map(RemoteFiles.cleaned) == Seq("a.txt", "b.txt", "passwd", "file", "file", "xy", "invoicefdp.exe", "ab.txt"))
  }
}
