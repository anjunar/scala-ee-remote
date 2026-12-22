package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.remote.{Remote, RemotePages, RemoteSettings}
import com.anjunar.scalaee.servlet.container.{DeploymentManager, Servlets}
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

import scala.concurrent.duration.*
import scala.concurrent.{Await, Future}

/** A server with two applications: `/open`, for everybody, and `/`, for who is signed in. A `GET` of `/login?user=ada`
  * signs in, `/logout` ends the session.
  */
final class TestServer(port: Int, open: RemoteSettings => RemoteSettings = identity, closed: RemoteSettings => RemoteSettings = identity) {
  private val info = Servlets.deployment

  private object Sessions extends HttpServlet {
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = {
      if (request.servletPath == "/login") request.getSession().setAttribute("user", request.getParameter("user").getOrElse("nobody"))
      else if (request.servletPath == "/logout") request.getSession(false).foreach(_.invalidate())
      response.contentType = "text/plain"
      response.writer.write(s"${forAll.size} ${forAll.connected} ${forUsers.size} ${forUsers.connected} ${TestPages.living.get}")
    }
  }

  info.addServlet(Servlets.servlet("sessions", Sessions).addMappings("/login", "/logout", "/count"))

  val forAll: RemotePages =
    Remote.install(info, open(RemoteSettings().setName("open").setPath("/open").setAnonymous(true).setTitle("Open")))(TestPages.of)

  val forUsers: RemotePages =
    Remote.install(info, closed(RemoteSettings().setTitle("Closed").setUser(_.getSession(false).flatMap(_.getAttribute("user")).map(_.toString))))(TestPages.of)

  private val manager: DeploymentManager = {
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    manager
  }

  private val server    = HttpServer.builder.addHttpListener(port, "127.0.0.1").setHandler(manager.start()).build()
  private val listeners = Await.result(server.start(), 10.seconds)

  val address: String = s"127.0.0.1:${listeners.head.address.port}"

  def stopDeployment(): Unit = manager.stop()

  def stop(): Unit = {
    manager.stop()
    val _ = Await.ready(Future.successful(server.stop()), 10.seconds)
  }
}

object TestServer {

  /** The server of the browser checks: the port, and the grace period in milliseconds. */
  def main(args: Array[String]): Unit = {
    val grace  = args.lift(1).fold(60000)(_.toInt).millis
    val server = new TestServer(args.headOption.fold(0)(_.toInt), _.setGrace(grace), _.setGrace(grace))
    System.out.println(s"listening ${server.address}")
    System.out.flush()
    Thread.currentThread.join()
  }
}
