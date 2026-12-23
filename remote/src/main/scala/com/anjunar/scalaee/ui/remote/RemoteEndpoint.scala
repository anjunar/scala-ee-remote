package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.browser.Engine
import com.anjunar.scalaee.websocket.{CloseCode, CloseCodes, CloseReason, OnClose, OnMessage, Session}

import scala.util.control.NonFatal

/** The endpoint through which browsers show the pages of `ui` (docs/ARCHITECTURE.md 16.3):
  *
  * {{{
  * @ServerEndpoint("/ui")
  * class UiEndpoint(ui: RemoteUi) extends RemoteEndpoint(ui)
  * }}}
  *
  * It is a WebSocket endpoint like any other: made for each connection by the deployment's factory, with the handshake,
  * the origins and the limits of the deployment. What a browser says at once has no more than 48 KiB.
  */
abstract class RemoteEndpoint(ui: RemoteUi) {

  // The connection's callbacks run one after the other.
  private var page: Option[RemotePage]             = None
  private var connection: Option[RemoteConnection] = None

  /** What is there of a message that comes in parts. */
  private var parts = new java.lang.StringBuilder

  /** Who is asking, from the connection's handshake. A page is given back only to the caller who opened it: what is `==`
    * to the first answer. That is what a [[RemoteHandshake]] has read; without one nobody is told apart, and the page's
    * secret token has to do.
    */
  protected def caller(session: Session): Any = session.userProperties.getOrElse(RemoteCaller.Key, None)

  /** The connection is over, however it ended. Runs once, last. The page may live on, for another connection. */
  protected def left(): Unit = ()

  @OnMessage
  final def message(text: String, session: Session): Unit = {
    page.foreach(_.heardFrom())
    if (!text.startsWith(RemoteEndpoint.Part) && !text.startsWith(RemoteEndpoint.LastPart)) take(text, session)
    // Written as JSON a text may be twice as long.
    else if (parts.length + text.length > 2L * ui.settings.longestText) session.close(CloseReason(RemoteConnection.TooLong, "more than a page takes"))
    else {
      val _ = parts.append(text, 1, text.length)
      if (text.startsWith(RemoteEndpoint.Part)) pong(session)
      else {
        val whole = parts.toString
        parts = new java.lang.StringBuilder
        take(whole, session)
      }
    }
  }

  /** The browser hears that somebody is there, also while a long message is on its way. */
  private def pong(session: Session): Unit = { val _ = session.sendText("""{"pong":true}""") }

  private def take(text: String, session: Session): Unit = {
    val parsed =
      try Engine.parseJson(text)
      catch { case NonFatal(_) => null }
    parsed match {
      case RemoteEndpoint.Message(message) =>
        if (message.has("ping")) {
          pong(session)
          if (message.has("idle")) page.foreach(_.unused(message.int("idle"), message.int("hidden")))
        }
        else if (message.has("open")) open(message, session)
        else if (message.has("leave")) page.foreach(_.end())
        else if (message.has("seen") || message.has("n")) page.foreach { page =>
          if (message.has("seen")) page.seen(message.int("seen"))
          if (message.has("n")) page.event(message.event)
        }
        else refuse(session)
      case _ => refuse(session)
    }
  }

  @OnClose
  final def closed(): Unit =
    try connection.foreach(gone => page.foreach(_.lost(gone)))
    finally left()

  private def refuse(session: Session): Unit = session.close(CloseReason(CloseCodes.ProtocolError, "no message of a remote page"))

  private def open(message: RemoteEndpoint.Message, session: Session): Unit =
    if (page.nonEmpty) refuse(session)
    else {
      val url  = message.text("open")
      val here = new RemoteEndpoint.Connection(session)
      val who  = caller(session)
      connection = Some(here)
      page = Option(message.text("token")).filter(_.nonEmpty)
        .flatMap(ui.resume(_, message.int("last"), who, here))
        .orElse(if (url.startsWith("/")) ui.open(url, message.text("cookies"), message.text("state"), message.has("token"), session, who, here) else None)
      if (page.isEmpty) session.close(CloseReason(CloseCodes.TryAgainLater, "no page now"))
    }
}

private object RemoteEndpoint {

  final class Connection(session: Session) extends RemoteConnection {
    def send(text: String): Unit = { val _ = session.sendText(text) }

    def close(reason: String, code: CloseCode): Unit = session.close(CloseReason(code, reason))
  }

  private val Part     = "+"
  private val LastPart = "="

  /** A message as a browser sends it: in parts if it is long, each with a mark before it. The limit of a deployment is 64 KiB unless it sets
    * another, and a character may have three bytes.
    */
  private[remote] def inParts(message: String): Vector[String] =
    if (message.length <= PartLength) Vector(message)
    else {
      def cut(from: Int): Vector[String] = {
        val end = from + PartLength
        if (end >= message.length) Vector(LastPart + message.substring(from))
        else {
          // Both halves of a character go together.
          val until = if (Character.isHighSurrogate(message.charAt(end - 1))) end - 1 else end
          (Part + message.substring(from, until)) +: cut(until)
        }
      }
      cut(0)
    }

  private final val PartLength = 16000

  /** A message with its members, whatever they are: a browser can send anything. */
  final class Message(members: Map[?, ?]) {
    private val all = members.asInstanceOf[Map[String, Any]]

    def has(name: String): Boolean = all.contains(name)

    def text(name: String): String = all.get(name) match {
      case Some(text: String) => text
      case _                  => ""
    }

    def int(name: String): Int = all.get(name).fold(0)(whole)

    private def number(name: String): Double = all.get(name).fold(0.0)(real)

    private def flag(name: String): Boolean = all.contains(name)

    private def list(name: String): Vector[?] = all.get(name) match {
      case Some(members: Vector[?]) => members
      case _                        => Vector.empty
    }

    def event: BrowserEvent =
      new BrowserEvent(
        target = int("on"),
        kind = text("type"),
        number = int("n"),
        values = list("values").collect {
          case Vector(number, value)                    => whole(number) -> value
          case Vector(number, start, end, text: String) => whole(number) -> new Edited(whole(start), whole(end), text)
        },
        news = list("news").collect { case told: Vector[?] if told.nonEmpty => whole(told.head) -> told.tail.map(real) },
        url = Some(text("url")).filter(_.startsWith("/")),
        bubbles = !flag("alone"),
        key = text("key"),
        button = if (flag("button")) int("button") else -1,
        x = number("x"),
        y = number("y"),
        alt = flag("alt"),
        ctrl = flag("ctrl"),
        meta = flag("meta"),
        shift = flag("shift"),
        isRepeated = flag("repeat"),
        isComposing = flag("composing"),
        detail = text("data"),
        scrollTop = number("top"),
        scrollLeft = number("left"),
        refused = list("not").collect { case Vector(number, why: String) => real(number).toInt -> why },
        isInner = flag("inner")
      )
  }

  object Message {
    def unapply(parsed: Any): Option[Message] = parsed match {
      case members: Map[?, ?] => Some(new Message(members))
      case _                  => None
    }
  }

  /** No browser has anything a billion pixels away. */
  private def real(value: Any): Double = value match {
    case number: Double => math.max(-Farthest, math.min(number, Farthest))
    case number: Int    => real(number.toDouble)
    case _              => 0
  }
  private final val Farthest = 1e9

  private def whole(value: Any): Int = value match {
    case number: Int                                                    => number
    case number: Double if number >= 0 && number <= Int.MaxValue / 2 => number.toInt
    case _                                                              => 0
  }
}
