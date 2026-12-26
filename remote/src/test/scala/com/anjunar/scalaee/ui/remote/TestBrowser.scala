package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.browser.Engine
import com.anjunar.scalaee.ui.remote.testkit.Mirror
import com.anjunar.scalaee.websocket.{CloseReason, Session}

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable
import scala.concurrent.duration.DurationInt
import scala.concurrent.{ExecutionContext, Future, Promise}

final class TestEndpoint(ui: RemoteUi, who: Any, from: Option[String] = None) extends RemoteEndpoint(ui) {
  override protected def caller(session: Session): Any             = who
  override protected def address(session: Session): Option[String] = from
}

/** A connection in memory. What the page sends waits in `inbox` until the browser reads it. */
final class TestSession extends Session {
  val id: String                              = s"s${TestSession.numbers.incrementAndGet()}"
  @volatile var isOpen: Boolean               = true
  @volatile var closed: Option[CloseReason]   = None
  val requestUri: String                      = "/ui"
  val queryString: Option[String]             = None
  val pathParameters: Map[String, String]     = Map.empty
  val userProperties: mutable.Map[String, Any] = mutable.Map.empty

  private val waiting = mutable.Queue.empty[String]

  def sendText(text: String): Future[Unit] =
    if (!isOpen) Future.failed(new IOException("closed"))
    else {
      waiting.synchronized(waiting.enqueue(text))
      Future.unit
    }
  def close(): Unit                    = isOpen = false
  def close(reason: CloseReason): Unit = if (isOpen) { closed = Some(reason); isOpen = false }

  def next(): Option[String] = waiting.synchronized(Option.when(waiting.nonEmpty)(waiting.dequeue()))
  def size: Int              = waiting.synchronized(waiting.size)
}

object TestSession { private val numbers = new AtomicInteger }

/** The browser's program as far as the protocol goes, over a [[Mirror]] instead of a document. */
final class TestBrowser(ui: RemoteUi, val url: String = "/", who: Any = None, cookies: String = "", state: String = "", token0: String = "", from: Option[String] = None) {
  val mirror                                     = new Mirror
  var session                                    = new TestSession
  var endpoint                                   = new TestEndpoint(ui, who, from)
  var token                                      = ""
  var got                                        = 0
  var said                                       = 0
  var done                                       = 0
  var trees                                      = 0
  var confirms                                   = true
  val undone: mutable.ArrayBuffer[(Int, String)] = mutable.ArrayBuffer.empty
  val texts: mutable.ArrayBuffer[String]         = mutable.ArrayBuffer.empty
  val kept: mutable.ArrayBuffer[String]          = mutable.ArrayBuffer.empty

  tell {
    val hello = new JsonText().raw("{\"open\":").string(url)
    Seq("cookies" -> cookies, "state" -> state, "token" -> token0).foreach((name, text) => if (text.nonEmpty) hello.raw(s",\"$name\":").string(text))
    hello.raw('}').toString
  }

  def tell(text: String): Unit = endpoint.message(text, session)

  /** Reads every message that is there. */
  def read(): this.type = {
    var next = session.next()
    while (next.nonEmpty) {
      texts += next.get
      follow(Mirror.parse(next.get))
      next = session.next()
    }
    this
  }

  private def follow(message: Map[String, Any]): Unit = {
    def finish(): Unit = message.get("done").foreach { number =>
      done = number.asInstanceOf[Number].intValue
      undone.filterInPlace(_._1 > done)
    }
    message.get("keep").foreach(kept += _.toString)
    if (message.contains("resumed")) {
      finish()
      undone.foreach((_, text) => tell(text))
    } else message.get("n").foreach { number =>
      if (message.contains("tree")) {
        got = 0
        done = 0
        said = 0
        undone.clear()
        token = message("token").toString
        trees += 1
        mirror.begin(message("tree"))
      } else if (number.asInstanceOf[Number].intValue != got + 1) throw new IllegalStateException(s"message $number after $got")
      finish()
      message.get("do").foreach(mirror.follow)
      got = number.asInstanceOf[Number].intValue
      if (confirms) tell(s"""{"seen":$got}""")
    }
  }

  /** Tells an event, as the browser's program does: numbered, and kept until the page is done with it. */
  def event(node: Mirror.Element, kind: String, more: String = ""): Unit = say(s""""on":${mirror.numberOf(node)},"type":"$kind"$more""")

  def say(members: String): Unit = {
    said += 1
    val text = s"""{"n":$said,$members}"""
    undone += said -> text
    if (session.isOpen) tell(text)
  }

  def click(node: Mirror.Element, more: String = ""): Unit = event(node, "click", more)

  /** The user makes `value` of a control, which the browser shows at once. */
  def enter(node: Mirror.Element, value: String | Boolean, kind: String = "input"): Unit = {
    val json = value match {
      case text: String => node.properties("value") = text; new JsonText().string(text).toString
      case truth: Boolean => node.properties("checked") = truth; truth.toString
    }
    event(node, kind, s""","values":[[${mirror.numberOf(node)},$json]]""")
  }

  /** The connection breaks: what is on its way in either direction is lost. */
  def lose(): Unit = {
    session.isOpen = false
    endpoint.closed()
  }

  def comeBack(as: Any = who, from: Option[String] = from): Unit = {
    session = new TestSession
    endpoint = new TestEndpoint(ui, as, from)
    tell(s"""{"open":"$url","token":"$token","last":$got}""")
  }
}

object TestBrowser {

  /** Waits until `condition` is true, for three seconds at most. */
  def until(condition: => Boolean)(using ExecutionContext): Future[Unit] = untilWithin(3)(condition)

  def untilWithin(seconds: Int)(condition: => Boolean)(using ExecutionContext): Future[Unit] = {
    val result = Promise[Unit]()
    def look(left: Int): Unit =
      try
        if (condition) result.success(())
        else if (left == 0) result.failure(new IllegalStateException("it did not come"))
        else { val _ = Engine.after(5.millis)(look(left - 1)) }
      catch { case error: Throwable => result.failure(error) }
    look(seconds * 200)
    result.future
  }
}
