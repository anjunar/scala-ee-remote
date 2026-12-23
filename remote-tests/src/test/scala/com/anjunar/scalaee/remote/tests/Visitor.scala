package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.remote.internal.RemoteLine

import java.net.{URI, URLEncoder}
import java.net.http.{HttpClient, HttpRequest, HttpResponse, WebSocket}
import java.util.concurrent.{CompletableFuture, CompletionStage, LinkedBlockingQueue, TimeUnit}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** A browser as far as the connection goes: it keeps its cookies, gets the document, and speaks with the page without
  * showing it.
  */
final class Visitor(server: String) {
  private val client  = HttpClient.newHttpClient()
  private val cookies = mutable.LinkedHashMap.empty[String, String]

  def get(path: String, headers: (String, String)*): HttpResponse[String] = send("GET", path, headers)

  def send(method: String, path: String, headers: Seq[(String, String)] = Nil): HttpResponse[String] = {
    val request = HttpRequest.newBuilder(URI.create(s"http://$server$path")).method(method, HttpRequest.BodyPublishers.noBody)
    (headers ++ cookieHeader).foreach((name, value) => request.header(name, value))
    val response = client.send(request.build(), HttpResponse.BodyHandlers.ofString())
    response.headers.allValues("Set-Cookie").asScala.foreach { cookie =>
      val Array(name, value) = cookie.takeWhile(_ != ';').split("=", 2): @unchecked
      cookies(name) = value
    }
    response
  }

  /** Sends a file as the player does it, `size` being what it says and not what it sends. */
  def upload(address: String, name: String, kind: String, content: Array[Byte], size: Long = -1): HttpResponse[String] = {
    val request = HttpRequest.newBuilder(URI.create(s"http://$server$address")).POST(HttpRequest.BodyPublishers.ofByteArray(content))
    val headers = Seq("Content-Type" -> kind, "X-Remote-File" -> URLEncoder.encode(name, "UTF-8").replace("+", "%20"), "X-Remote-Size" -> s"${if (size < 0) content.length else size}")
    (headers ++ cookieHeader).foreach((name, value) => request.header(name, value))
    client.send(request.build(), HttpResponse.BodyHandlers.ofString())
  }

  private def cookieHeader: Seq[(String, String)] =
    if (cookies.isEmpty) Nil else Seq("Cookie" -> cookies.map((name, value) => s"$name=$value").mkString("; "))

  /** What the document at `path` tells the player. */
  def start(path: String): Visitor.Start = {
    val json = """data-remote="([^"]*)"""".r.findFirstMatchIn(get(path).body).get.group(1).replace("&quot;", "\"").replace("&amp;", "&")
    // One that waits for its user asks for a ticket when they are there.
    Visitor.read(if (json.contains("\"ticket\":")) json else get(""""again":"([^"]*)"""".r.findFirstMatchIn(json).get.group(1)).body)
  }

  def connect(socket: String, headers: (String, String)*): Line = new Line(socket, headers)

  /** Opens the page at `path`. */
  def open(path: String): Line = open(path, start(path))

  def open(path: String, from: Visitor.Start): Line = open(path, from, Nil*)

  def open(path: String, from: Visitor.Start, more: (String, String)*): Line = {
    val line = connect(from.socket)
    line.hello(from.ticket, path, more*)
    line.page = line.expect("welcome").linesIterator.find(_.startsWith("page: ")).get.stripPrefix("page: ")
    line
  }

  final class Line(socket: String, headers: Seq[(String, String)]) {
    private val received = new LinkedBlockingQueue[String]
    val all              = mutable.ArrayBuffer.empty[String] // batches
    var page             = ""
    private var number   = 0
    @volatile var closed = 0

    private val listener = new WebSocket.Listener {
      private val text = new StringBuilder
      override def onText(socket: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] = {
        text.append(data)
        if (last) { received.add(text.toString); text.clear() }
        super.onText(socket, data, last)
      }
      override def onClose(socket: WebSocket, code: Int, reason: String): CompletionStage[?] = {
        closed = code
        received.add(s"closed $code")
        CompletableFuture.completedFuture(null)
      }
      override def onError(socket: WebSocket, error: Throwable): Unit = { val _ = received.add(s"closed $error") }
    }

    private val web = {
      val builder = client.newWebSocketBuilder()
      (headers ++ cookieHeader).foreach((name, value) => builder.header(name, value))
      builder.buildAsync(URI.create(s"ws://$server$socket"), listener).get(10, TimeUnit.SECONDS)
    }

    def say(message: String): Unit = { val _ = web.sendText(message, true).get(10, TimeUnit.SECONDS) }

    def hello(ticket: String, address: String, more: (String, String)*): Unit = {
      val values = mutable.LinkedHashMap("version" -> RemoteLine.Version, "ticket" -> ticket, "address" -> address, "language" -> "de", "zone" -> "Europe/Berlin", "window" -> "1200x800")
      more.foreach((name, value) => values(name) = value)
      say(values.map((name, value) => s"\n$name: $value").mkString("hello", "", ""))
    }

    /** The next message that begins like this, passing over others. */
    def expect(start: String, seconds: Int = 10): String = {
      val until                 = System.nanoTime + seconds * 1000000000L
      var found: String | Null = null
      while (found == null) {
        val message = received.poll(math.max(1, until - System.nanoTime), TimeUnit.NANOSECONDS)
        if (message == null) throw new AssertionError(s"No message begins with '$start'. The batches: ${all.mkString(" ").takeRight(2000)}")
        if (message.startsWith("[")) all += message
        if (message.startsWith(start)) found = message
        else if (message.startsWith("closed") || message.startsWith("goodbye")) throw new AssertionError(s"'$message' instead of '$start'")
      }
      found
    }

    /** The next batch that has this in it. */
    def expectBatch(part: String): String = {
      var batch = expect("[")
      while (!batch.contains(part)) batch = expect("[")
      batch
    }

    def reason(): String = expect("goodbye").linesIterator.drop(1).next().stripPrefix("reason: ")

    def isQuiet(millis: Long): Boolean = received.poll(millis, TimeUnit.MILLISECONDS) == null

    def applied: Int = all.lastOption.fold(0)(_.drop(1).takeWhile(_.isDigit).toInt)

    /** The element with this id, and the rule under which it listens: the last one, where it has one of the form's own before. */
    private def element(id: String, event: String): (Int, Int) = {
      val found = s"""\\[(\\d+),"[a-z-]+",\\[[^\\]]*"id","$id".*?\\["$event"(?:,(\\d+))?(?:,"$event",(\\d+))?""".r.findFirstMatchIn(all.mkString)
        .getOrElse(throw new AssertionError(s"There is no '$id' in ${all.mkString}"))
      (found.group(1).toInt, Option(found.group(3)).orElse(Option(found.group(2))).fold(0)(_.toInt))
    }

    def message(id: String, event: String = "click"): String = {
      val (node, rule) = element(id, event)
      number += 1
      s"""[$number,$applied,[],"$event",[0,0,1,1],$node,$rule]"""
    }

    def click(id: String): Unit = say(message(id))

    private var edits = 0

    /** Types into the field with this id. */
    def enter(id: String, value: String): Unit = say(edit(id, value))

    /** The message with which the player says it. */
    def edit(id: String, value: String, isText: Boolean = true): String = {
      val (node, rule) = element(id, "input")
      number += 1
      edits += 1
      s"""[$number,$applied,[$node,$edits,${if (isText) s"\"$value\"" else value}],"input",[],$node,$rule]"""
    }

    /** The browser has gone to another address. */
    def move(address: String): Unit = {
      number += 1
      say(s"""[$number,$applied,[],"$address"]""")
    }

    /** What the browser has to keep of the page. */
    def state(seconds: Int = 5): String = expect("state", seconds).linesIterator.drop(1).next().stripPrefix("data: ")

    /** The page tells nothing of this kind for a while. */
    def isSilent(start: String, millis: Long): Boolean = {
      val until = System.nanoTime + millis * 1000000
      var found = false
      while (!found && System.nanoTime < until) {
        val message = received.poll(math.max(1, until - System.nanoTime), TimeUnit.NANOSECONDS)
        if (message != null) {
          if (message.startsWith("[")) all += message
          found = message.startsWith(start)
        }
      }
      !found
    }

    /** The network breaks: nobody says goodbye. */
    def cut(): Unit = web.abort()
  }
}

object Visitor {
  final case class Start(json: String, socket: String, ticket: String)

  def read(json: String): Start = {
    def value(name: String): String = s""""$name":"([^"]*)"""".r.findFirstMatchIn(json).get.group(1)
    Start(json, value("socket"), value("ticket"))
  }
}
