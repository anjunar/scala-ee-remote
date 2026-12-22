package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.remote.{Remote, RemotePages, RemoteSettings}
import com.anjunar.scalaee.servlet.container.{DeploymentManager, Servlets}
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}

import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.concurrent.{Await, Future}

/** The server of the tests, with three applications: `/open`, for everybody, `/brief`, which waits for nobody long, and `/`, for who is
  * signed in. A `GET` of `/login?user=ada` signs in, `/logout` ends the session. `/client` is a page
  * that runs in the browser and shows one of the server's; its program is the file `client`.
  */
final class TestServer(
    port: Int,
    open: RemoteSettings => RemoteSettings = identity,
    closed: RemoteSettings => RemoteSettings = identity,
    client: Option[Path] = None
) {
  private val info = Servlets.deployment

  private object Sessions extends HttpServlet {
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = {
      if (request.servletPath == "/login") request.getSession().setAttribute("user", request.getParameter("user").getOrElse("nobody"))
      else if (request.servletPath == "/logout") request.getSession(false).foreach(_.invalidate())
      response.contentType = "text/plain"
      response.writer.write(s"${forAll.size} ${forAll.connected} ${forUsers.size} ${forUsers.connected} ${TestPages.living.get}")
    }
  }

  private object Client extends HttpServlet {
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      if (client.isEmpty) response.sendError(404)
      else if (request.servletPath == "/client.js") {
        response.contentType = "text/javascript;charset=UTF-8"
        response.writer.write(Files.readString(client.get))
      } else {
        response.contentType = "text/html;charset=UTF-8"
        response.writer.write(
          """<!doctype html><html lang="en"><head><title>Client</title></head><body><div id="root"></div><script type="module" src="/client.js"></script></body></html>"""
        )
      }
  }

  info.addServlet(Servlets.servlet("sessions", Sessions).addMappings("/login", "/logout", "/count"))
  info.addServlet(Servlets.servlet("client", Client).addMappings("/client", "/client.js"))

  val forAll: RemotePages =
    Remote.install(info, open(RemoteSettings().setName("open").setPath("/open").setAnonymous(true).setTitle("Open")))(TestPages.of)

  Remote.install(info, RemoteSettings().setName("brief").setPath("/brief").setAnonymous(true).setGrace(1.second))(TestPages.of)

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

  /** The server of the browser checks: its port, and the program of `/client`. */
  def main(args: Array[String]): Unit = {
    val server = new TestServer(args.headOption.fold(0)(_.toInt), client = args.lift(1).map(Path.of(_)))
    System.out.println(s"listening ${server.address}")
    System.out.flush()
    Thread.currentThread.join()
  }
}
