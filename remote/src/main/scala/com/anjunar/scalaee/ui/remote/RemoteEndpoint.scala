package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.ui.browser.Engine
import com.anjunar.scalaee.websocket.{CloseCode, CloseCodes, CloseReason, OnClose, OnMessage, OnOpen, Session}

import scala.concurrent.duration.{DurationInt, FiniteDuration}
import scala.util.control.NonFatal

/** The endpoint through which browsers show the pages of `ui` (docs/ARCHITECTURE.md 16.3):
  *
  * {{{
  * @ServerEndpoint("/ui")
  * class UiEndpoint(ui: RemoteUi) extends RemoteEndpoint(ui)
  * }}}
  *
  * It is a WebSocket endpoint like any other: made for each connection by the deployment's factory, with the handshake,
  * the origins and the limits of the deployment. What a browser says at once has no more than 48 KiB. The methods for the
  * connection's events are all here: an application has [[caller]] and [[left]].
  */
abstract class RemoteEndpoint(ui: RemoteUi) {

  // The connection's callbacks run one after the other.
  private var page: Option[RemotePage]             = None
  private var connection: Option[RemoteConnection] = None

  /** What is there of a message that comes in parts, and the room that it takes. */
  private var parts = new java.lang.StringBuilder
  private val room  = new ui.TextRoom

  private var patience = Subscription.empty

  /** Who is asking, from the connection's handshake. A page is given back only to the caller who opened it: what is `==`
    * to the first answer. That is what a [[RemoteHandshake]] has read; without one nobody is told apart, and the page's
    * secret token has to do.
    */
  protected def caller(session: Session): Any = session.userProperties.getOrElse(RemoteCaller.Key, None)

  /** The address that the browser has come from, as the connection's [[RemoteHandshake]] says it, if it does: for
    * [[RemoteSettings.withMaxPagesEach]]. A page goes on for its caller also from another one, as a telephone has them.
    */
  protected def address(session: Session): Option[String] =
    session.userProperties.get(RemoteCaller.AddressKey).collect { case address: String => address }

  /** The connection is over, however it ended. Runs once, last. The page may live on, for another connection. */
  protected def left(): Unit = ()

  /** How long a connection may be there without asking for a page. A browser asks at once. */
  private[remote] def waitsFor: FiniteDuration = 30.seconds

  @OnOpen
  final def opened(session: Session): Unit =
    patience = Engine.after(waitsFor)(session.close(CloseReason(RemoteConnection.Full, "nobody has asked for a page")))

  @OnMessage
  final def message(text: String, session: Session): Unit = {
    page.foreach(_.heardFrom())
    if (!text.startsWith(RemoteEndpoint.Part) && !text.startsWith(RemoteEndpoint.LastPart)) take(text, session)
    else if (parts.length + text.length > mostNow) session.close(CloseReason(RemoteConnection.TooLong, "more than a page takes"))
    else if (!room.holds(parts.length + text.length)) session.close(CloseReason(RemoteConnection.Full, "no room for long texts now"))
    else {
      val _ = parts.append(text, 1, text.length)
      if (text.startsWith(RemoteEndpoint.Part)) pong(session)
      else {
        val whole = parts.toString
        parts = new java.lang.StringBuilder
        val _ = room.holds(0)
        take(whole, session)
      }
    }
  }

  /** How long a message may be: written as JSON a text may be twice as long. Who has no page yet asks for one, and has no text to tell. */
  private def mostNow: Long = if (page.isEmpty) RemoteEndpoint.MostAtFirst else 2L * ui.settings.longestText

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
  final def closed(): Unit = {
    patience.close()
    val _ = room.holds(0)
    try connection.foreach(gone => page.foreach(_.lost(gone)))
    finally left()
  }

  private def refuse(session: Session): Unit = session.close(CloseReason(CloseCodes.ProtocolError, "no message of a remote page"))

  private def open(message: RemoteEndpoint.Message, session: Session): Unit =
    if (page.nonEmpty) refuse(session)
    else {
      patience.close()
      val url  = message.short("open")
      val here = new RemoteEndpoint.Connection(session)
      val who  = caller(session)
      connection = Some(here)
      page = Option(message.text("token")).filter(_.nonEmpty)
        .flatMap(ui.resume(_, message.int("last"), who, here))
        .orElse(
          if (url.startsWith("/")) ui.open(url, message.short("cookies"), message.text("state"), message.has("token"), session, who, address(session), here)
          else None
        )
      if (page.isEmpty) session.close(CloseReason(RemoteConnection.Full, "no page now"))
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

  /** What asks for a page: an address, cookies, and what the last page has left behind, 32,000 characters of any script, encrypted and
    * written in Base64.
    */
  private final val MostAtFirst = 200_000

  /** How long that may be which a page keeps of its browser for as long as it lives. */
  private final val MostShort = 16 * 1024

  /** A message with its members, whatever they are: a browser can send anything. */
  final class Message(members: Map[?, ?]) {
    private val all = members.asInstanceOf[Map[String, Any]]

    def has(name: String): Boolean = all.contains(name)

    def text(name: String): String = all.get(name) match {
      case Some(text: String) => text
      case _                  => ""
    }

    /** An address or the cookies: too long a one is none. */
    def short(name: String): String = Some(text(name)).filter(_.length <= MostShort).getOrElse("")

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
        url = Some(short("url")).filter(_.startsWith("/")),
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
