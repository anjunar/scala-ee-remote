package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.browser.{Engine, EventDetails}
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
  * the origins and the limits of the deployment. A message of a browser has to fit into its longest text message.
  */
abstract class RemoteEndpoint(ui: RemoteUi) {

  // The connection's callbacks run one after the other.
  private var page: Option[RemotePage]             = None
  private var connection: Option[RemoteConnection] = None
  private var leaves                               = false

  /** Who is asking, from the connection's handshake. A page is given back only to the caller who opened it: what is `==`
    * to the first answer. `None`, the default, tells nobody apart, and the page's secret token has to do.
    */
  protected def caller(session: Session): Any = None

  /** The connection is over, however it ended. Runs once, last. The page may live on, for another connection. */
  protected def left(): Unit = ()

  @OnMessage
  final def message(text: String, session: Session): Unit = {
    val parsed =
      try Engine.parseJson(text)
      catch { case NonFatal(_) => null }
    page.foreach(_.heardFrom())
    parsed match {
      case RemoteEndpoint.Message(message) =>
        if (message.has("ping")) { val _ = session.sendText("""{"pong":true}""") }
        else if (message.has("seen")) page.foreach(_.seen(message.int("seen")))
        else if (message.has("open")) open(message, session)
        else if (message.has("leave")) leaves = true
        else if (message.has("n")) page.foreach(_.event(message.event))
        else refuse(session)
      case _ => refuse(session)
    }
  }

  @OnClose
  final def closed(): Unit =
    try connection.foreach(gone => page.foreach(_.lost(gone, leaves)))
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
        .orElse(if (url.startsWith("/")) ui.open(url, message.text("cookies"), session, who, here) else None)
      if (page.isEmpty) session.close(CloseReason(CloseCodes.TryAgainLater, "no page now"))
    }
}

private object RemoteEndpoint {

  final class Connection(session: Session) extends RemoteConnection {
    def send(text: String): Unit = { val _ = session.sendText(text) }

    // 4000 to 4999 are an application's own; the client takes any of them for a reason to come back.
    def close(reason: String): Unit = session.close(CloseReason(CloseCode(4000), reason))
  }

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

    def event: BrowserEvent =
      new BrowserEvent(
        number = int("n"),
        values = all.get("values") match {
          case Some(pairs: Vector[?]) => pairs.collect { case Vector(number, value) => whole(number) -> value }
          case _                      => Vector.empty
        },
        sizes = all.get("sizes") match {
          case Some(sizes: Vector[?]) =>
            sizes.collect { case Vector(number, width, height, outer) => whole(number) -> BrowserSize.of(real(width), real(height), real(outer)) }
          case _ => Vector.empty
        },
        url = Some(text("url")).filter(_.startsWith("/")),
        target = int("on"),
        kind = text("type"),
        bubbles = !flag("alone"),
        details = new EventDetails(
          key = text("key"),
          code = text("code"),
          button = int("button"),
          x = number("x"),
          y = number("y"),
          alt = flag("alt"),
          ctrl = flag("ctrl"),
          meta = flag("meta"),
          shift = flag("shift"),
          repeat = flag("repeat"),
          composing = flag("composing"),
          handled = false,
          data = text("data"),
          focusVisible = flag("visible"),
          scrollTop = number("top"),
          scrollLeft = number("left")
        )
      )
  }

  object Message {
    def unapply(parsed: Any): Option[Message] = parsed match {
      case members: Map[?, ?] => Some(new Message(members))
      case _                  => None
    }
  }

  private def real(value: Any): Double = value match {
    case number: Double => number
    case number: Int    => number.toDouble
    case _              => 0
  }

  private def whole(value: Any): Int = value match {
    case number: Int                                                    => number
    case number: Double if number >= 0 && number <= Int.MaxValue / 2 => number.toInt
    case _                                                              => 0
  }
}
