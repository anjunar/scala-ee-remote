package com.anjunar.scalaee.ui.remote.testkit

import com.anjunar.scalaee.ui.remote.{RemoteEndpoint, RemoteUi}
import com.anjunar.scalaee.websocket.{CloseReason, Session}

import java.io.IOException
import scala.collection.mutable
import scala.concurrent.Future

/** The pages of `ui` without a server: each message is a call. */
private[testkit] final class Memory(ui: RemoteUi, who: Any) extends TestPage.Server {
  private val lists = mutable.LinkedHashMap.empty[String, String]

  def cookies: String = lists.map((name, value) => s"$name=$value").mkString("; ")

  def keep(cookie: String): Unit = {
    val (name, value) = cookie.takeWhile(_ != ';').span(_ != '=')
    lists(name) = value.drop(1)
  }

  def load(address: String): TestFile               = noFiles()
  def upload(address: String, file: TestFile): Unit = noFiles()
  private def noFiles(): Nothing                    = throw new AssertionError("Files go by HTTP: use a TestBrowser, with the application on a server.")

  def connect(received: String => Unit, ended: Int => Unit): TestPage.Wire = {
    val session  = new MemorySession(received, ended)
    val endpoint = new RemoteEndpoint(ui) { override protected def caller(session: Session): Any = who }
    new TestPage.Wire {
      def send(text: String): Unit = if (session.isOpen) endpoint.message(text, session)
      def close(): Unit            = {
        session.isOpen = false
        endpoint.closed()
      }
    }
  }
}

private final class MemorySession(received: String => Unit, ended: Int => Unit) extends Session {
  val id: String                               = "memory"
  @volatile var isOpen: Boolean                = true
  val requestUri: String                       = "/ui"
  val queryString: Option[String]              = None
  val pathParameters: Map[String, String]      = Map.empty
  val userProperties: mutable.Map[String, Any] = mutable.Map.empty

  def sendText(text: String): Future[Unit] =
    if (isOpen) { received(text); Future.unit } else Future.failed(new IOException("closed"))
  def close(): Unit                    = isOpen = false
  def close(reason: CloseReason): Unit = if (isOpen) { isOpen = false; ended(reason.code.code) }
}
