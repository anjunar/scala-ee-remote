package com.anjunar.scalaee.ui.browsertests

import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.remote.client.{Pipe, RemoteClient}
import com.anjunar.scalaee.ui.remote.{RemoteEndpoint, RemoteUi, RemoteVisit}
import com.anjunar.scalaee.websocket.{CloseCode, CloseCodes, CloseReason, Session}
import org.scalajs.dom

import scala.collection.mutable
import scala.concurrent.Future
import scala.scalajs.js

/** The connection in memory, seen from the page: what it sends arrives `latency` later, if there is a connection then. */
private final class MemorySession(deliver: String => Unit, ended: Int => Unit) extends Session {
  val id                                       = "memory"
  var isOpen: Boolean                          = true
  val requestUri                               = "/ui"
  val queryString: Option[String]              = None
  val pathParameters: Map[String, String]      = Map.empty
  val userProperties: mutable.Map[String, Any] = mutable.Map.empty

  def sendText(text: String): Future[Unit] = { deliver(text); Future.unit }
  def close(): Unit                        = close(CloseReason(CloseCodes.ClosedAbnormally))
  def close(reason: CloseReason): Unit     = if (isOpen) { isOpen = false; ended(reason.code.code) }
}

/** One direction of the connection: what is sent first arrives first, as over a WebSocket. Timers alone do not keep the
  * order: two that WebKit is given for the same moment may fire the wrong way round.
  */
private final class Lane {
  private final class Parcel(val open: () => Unit) { var isHere = false }
  private val sent = mutable.Queue.empty[Parcel]

  def later(milliseconds: Double)(body: => Unit): Unit = {
    val parcel = new Parcel(() => body)
    sent += parcel
    val _ = js.timers.setTimeout(milliseconds) {
      parcel.isHere = true
      while (sent.headOption.exists(_.isHere)) sent.dequeue().open()
    }
  }
}

/** A server of Scala EE UI Remote (16) and its browser in one document, with a connection in memory between them that a
  * test can delay and cut.
  */
final class RemoteBench(make: RemoteVisit => AbstractComponent) {
  private var ui                             = new RemoteUi(make)
  private var session: Option[MemorySession] = None
  private var isReachable                    = true

  /** How long a message is on its way, in milliseconds. */
  var latency: Double = 0

  /** What went to the server and what came from it. */
  val told: js.Array[String]  = js.Array()
  val heard: js.Array[String] = js.Array()

  private final class Endpoint extends RemoteEndpoint(ui)

  private val toServer  = new Lane
  private val toBrowser = new Lane

  private def later(body: => Unit): Unit = toBrowser.later(latency)(body)

  private def connect(opened: js.Function0[Unit], received: js.Function1[String, Unit], ended: js.Function1[Int, Unit]): Pipe = {
    val endpoint = new Endpoint
    var isOver   = false
    val here     = new MemorySession(
      text => { heard.push(text); later(if (!isOver) received(text)) },
      code => later(if (!isOver) { isOver = true; endpoint.closed(); ended(code) })
    )
    if (isReachable) { session = Some(here); later(opened()) }
    else later { isOver = true; ended(CloseCodes.ClosedAbnormally.code) }
    new Pipe {
      def send(text: String): Unit = { told.push(text); toServer.later(latency)(if (here.isOpen) endpoint.message(text, here)) }
      def close(): Unit            = toServer.later(latency)(here.close())
    }
  }

  /** Shows the page in `container`, which is this document or an element of it, once its user has done what `wake` says. */
  def start(container: dom.Node, delay: Double, wake: String = null): Unit = {
    latency = delay
    new RemoteClient(dom.document, container, (opened, received, ended) => connect(opened, received, ended), wake).start()
  }

  /** Cuts the connection, and with `reachable = false` keeps it cut until [[reach]]. */
  def cut(reachable: Boolean): Unit = {
    isReachable = reachable
    session.foreach(_.close())
  }
  def reach(): Unit = isReachable = true

  /** The server ends the connection for the reason that `code` is. */
  def end(code: Int): Unit = session.foreach(_.close(CloseReason(CloseCode(code))))

  /** The server starts anew: it knows nothing of the pages it had. */
  def restart(): Unit = {
    val old = ui
    ui = new RemoteUi(make)
    old.close()
  }

  /** The server takes no more pages until it is started anew. */
  def shut(): Unit = ui.close()

  def pages: Int = ui.size
}
