package com.anjunar.scalaee.ui.remote.testkit

import com.anjunar.scalaee.ui.remote.RemoteEndpoint

import java.net.http.{HttpClient, HttpRequest, HttpResponse, WebSocket, WebSocketHandshakeException}
import java.net.{URI, URLDecoder, URLEncoder}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{CompletionException, CompletionStage}
import scala.annotation.tailrec
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** A browser of one user, for an application on a server, with its deployment, its sign-in and its services:
  *
  * {{{
  * val browser = new TestBrowser(server.address)
  * browser.post("/sign-in", "user" -> "ada")
  * val page = browser.open("/customers")
  * page.button("New").click()
  * }}}
  *
  * It keeps its cookies, so its pages share a session. Another user is another browser. [[TestPage.apply]] does without a server.
  */
final class TestBrowser(address: String) {
  private val origin  = address.stripSuffix("/")
  private val client  = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
  private val cookies = mutable.LinkedHashMap.empty[String, String]

  def get(path: String): TestAnswer = send(path, None)

  /** Sends a form, as a page without Remote does. */
  def post(path: String, fields: (String, String)*): TestAnswer =
    send(path, Some(fields.map((name, value) => s"${URLEncoder.encode(name, UTF_8)}=${URLEncoder.encode(value, UTF_8)}").mkString("&")))

  /** Loads the document at `path` in a window of its own, and connects it to its page as the program does that the document names. */
  def open(path: String): TestPage = {
    val answer = get(path)
    val socket = TestBrowser.Socket.findFirstMatchIn(answer.body).map(_.group(1))
      .getOrElse(throw new AssertionError(s"The document at $path has no RemoteClient.script. The server answers ${answer.status}:\n${answer.body.take(1000)}"))
    new TestPage(new Server(socket), answer.path)
  }

  @tailrec private def send(path: String, form: Option[String], redirects: Int = 0): TestAnswer = {
    val request = asked(path)
    form.foreach(text => request.header("Content-Type", "application/x-www-form-urlencoded").header("Origin", origin).POST(HttpRequest.BodyPublishers.ofString(text)))
    val response = client.send(request.build(), HttpResponse.BodyHandlers.ofString())
    response.headers.allValues("Set-Cookie").forEach(keep)
    val next = response.headers.firstValue("Location")
    if (response.statusCode / 100 == 3 && next.isPresent && redirects < 10) {
      val to = response.uri.resolve(next.get)
      send(to.getRawPath + Option(to.getRawQuery).fold("")("?" + _), None, redirects + 1)
    } else new TestAnswer(response.statusCode, path, response.headers.map.asScala.map((name, values) => name.toLowerCase -> values.asScala.mkString(", ")).toMap, response.body)
  }

  private def asked(path: String): HttpRequest.Builder = {
    val request = HttpRequest.newBuilder(URI.create(origin + path))
    if (cookies.isEmpty) request else request.header("Cookie", written(cookies))
  }

  private def keep(cookie: String): Unit = {
    val (name, value) = cookie.takeWhile(_ != ';').span(_ != '=')
    if (cookie.toLowerCase.contains("max-age=0")) cookies.remove(name) else cookies(name) = value.drop(1)
  }

  private def written(known: Iterable[(String, String)]): String = known.map((name, value) => s"$name=$value").mkString("; ")

  private final class Server(socket: String) extends TestPage.Server {
    def cookies: String            = written(TestBrowser.this.cookies.filter(_._1.startsWith("ui-crawl-")))
    def keep(cookie: String): Unit = TestBrowser.this.keep(cookie)

    def load(address: String): TestFile = {
      val response    = client.send(asked(address).build(), HttpResponse.BodyHandlers.ofByteArray())
      val disposition = response.headers.firstValue("Content-Disposition").orElse("")
      if (response.statusCode != 200 || !disposition.startsWith("attachment")) throw new AssertionError(s"The server answers ${response.statusCode} to a file of the page's.")
      val name = TestBrowser.FileName.findFirstMatchIn(disposition).fold("")(found => URLDecoder.decode(found.group(1).replace("+", "%2B"), UTF_8))
      new TestFile(name, response.headers.firstValue("Content-Type").orElse(""), response.body)
    }

    def upload(address: String, file: TestFile): Unit = {
      val request = asked(address).header("Content-Type", file.contentType).header("Origin", origin)
        .header("X-File-Name", URLEncoder.encode(file.name, UTF_8).replace("+", "%20")).header("X-File-Size", file.content.length.toString)
        .POST(HttpRequest.BodyPublishers.ofByteArray(file.content))
      // What the server refuses the page says itself.
      val status = client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode
      if (status == 404) throw new AssertionError(s"The server has no address for the file $file.")
    }

    def connect(received: String => Unit, ended: Int => Unit): TestPage.Wire = {
      val listener = new WebSocket.Listener {
        private val text = new StringBuilder
        override def onText(socket: WebSocket, data: CharSequence, isLast: Boolean): CompletionStage[?] | Null = {
          text.append(data)
          if (isLast) { received(text.toString); text.clear() }
          socket.request(1)
          null
        }
        override def onClose(socket: WebSocket, code: Int, reason: String): CompletionStage[?] | Null = { ended(code); null }
        override def onError(socket: WebSocket, error: Throwable): Unit                               = ended(TestBrowser.Lost)
      }
      val request = client.newWebSocketBuilder().header("Origin", origin)
      if (TestBrowser.this.cookies.nonEmpty) request.header("Cookie", written(TestBrowser.this.cookies))
      val opened =
        try Some(request.buildAsync(URI.create(origin.replaceFirst("^http", "ws") + socket), listener).join())
        catch {
          case error: CompletionException =>
            // The server is there and says no: whoever this is has no page any more. Otherwise it may come back.
            ended(error.getCause match {
              case refused: WebSocketHandshakeException if refused.getResponse.statusCode < 500 => TestPage.Refused
              case _                                                                          => TestBrowser.Lost
            })
            None
        }
      new TestPage.Wire {
        // One after the other, as a WebSocket of the JDK's wants it. A connection that is over by now says so itself.
        def send(text: String): Unit = opened.foreach(socket => RemoteEndpoint.inParts(text).foreach(socket.sendText(_, true).exceptionally(_ => null).join()))
        def close(): Unit            = opened.foreach(_.sendClose(WebSocket.NORMAL_CLOSURE, "").exceptionally(_ => null).join())
      }
    }
  }
}

private object TestBrowser {
  private val Socket   = """data-socket="([^"]+)"""".r
  private val FileName = """filename\*=UTF-8''([^;]+)""".r

  /** The connection is gone without a word. */
  private final val Lost = 1006
}

/** What a server has answered: `path` is where a redirect led to, `headers` have their names in small letters. */
final class TestAnswer private[testkit] (val status: Int, val path: String, val headers: Map[String, String], val body: String) {
  override def toString: String = s"$status $path"
}
