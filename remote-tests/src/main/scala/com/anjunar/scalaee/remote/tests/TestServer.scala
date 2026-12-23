package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.cdi.se.SeContainerInitializer
import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.remote.cdi.RemoteCdi
import com.anjunar.scalaee.remote.ember.EmberInput
import com.anjunar.scalaee.remote.{Remote, RemotePages, RemoteSettings}
import com.anjunar.scalaee.servlet.{Authentication, DispatcherType, FilterChain}
import com.anjunar.scalaee.servlet.cdi.ServletCdi
import com.anjunar.scalaee.servlet.container.{DeploymentManager, Servlets}
import com.anjunar.scalaee.servlet.http.{HttpFilter, HttpServlet, HttpServletRequest, HttpServletResponse}

import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.concurrent.{Await, Future}

/** The server of the tests, with five applications: `/shop`, a whole one with CDI, `/open`, for everybody, `/brief`, which waits for nobody long, `/resting`, whose users have to do something, and `/`, for who is
  * signed in. A `GET` of `/login?user=ada` signs in, `/logout` ends the session. `/client` is a page
  * that runs in the browser and shows one of the server's; `/shell` is one with a router, and a part of its addresses is
  * the server's. The program of both is the file `client`.
  */
final class TestServer(
    port: Int,
    open: RemoteSettings => RemoteSettings = identity,
    closed: RemoteSettings => RemoteSettings = identity,
    client: Option[Path] = None
) {
  private val info = ServletCdi(TestServer.container).install(Servlets.deployment)

  private object Sessions extends HttpServlet {
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = {
      if (request.servletPath == "/login") {
        request.getSession().setAttribute("user", request.getParameter("user").getOrElse("nobody"))
        request.getParameter("seconds").foreach(seconds => request.getSession().maxInactiveInterval = seconds.toInt)
      }
      else if (request.servletPath == "/logout") request.getSession(false).foreach(_.invalidate())
      response.contentType = "text/plain"
      response.writer.write(s"${forAll.size} ${forAll.connected} ${forUsers.size} ${forUsers.connected} ${living}")
    }
  }

  /** Signs in, as an application does it before the pages: with a form, over HTTP. */
  private object SignIn extends HttpFilter {
    override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit = {
      val user = request.getSession(false).flatMap(_.getAttribute("user")).map(_.toString)
      if (user.nonEmpty) {
        request.setAuthentication(Authentication(user.get, Authentication.FormAuth, Set("seller")))
        chain.doFilter(request, response)
      } else if (request.servletPath.startsWith(Shop.Home) && request.method == "POST") {
        request.getSession().setAttribute("user", request.getParameter("user").getOrElse("nobody"))
        response.sendRedirect(request.requestURI)
      } else if (request.servletPath.startsWith(Shop.Home)) {
        response.contentType = "text/html;charset=UTF-8"
        response.writer.write("""<!doctype html><title>Sign in</title><form method="post"><input name="user" id="user"><button>Sign in</button></form>""")
      } else chain.doFilter(request, response)
    }
  }

  private object Who extends HttpServlet {
    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
      if (request.remoteUser.isEmpty) response.sendError(403)
      else {
        response.contentType = "text/plain;charset=UTF-8"
        response.writer.write(request.remoteUser.get)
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
          """<!doctype html><html lang="en"><head><title data-ui-head="title">Client</title></head><body><div id="root"></div><script type="module" src="/client.js"></script></body></html>"""
        )
      }
  }

  info.addServlet(Servlets.servlet("sessions", Sessions).addMappings("/login", "/logout", "/count"))
  info.addServlet(Servlets.servlet("client", Client).addMappings("/client", "/shell/*", "/client.js"))

  info.addServlet(Servlets.servlet("pictures", TestDocuments.Pictures).addMappings("/pictures", "/pictures/*"))
  info.addServlet(Servlets.servlet("who", Who).addMapping("/who"))
  info.addFilter(Servlets.filter("sign-in", SignIn).setAsyncSupported(true))
  info.addFilterUrlMapping("sign-in", "/*", DispatcherType.Request)

  val forAll: RemotePages =
    Remote.install(info, open(RemoteSettings().setName("open").setPath("/open").setAnonymous(true).setTitle("Open").setSecret(TestServer.Secret).setFormMapper(TestForms.mapper).addIslands(TestIslands.code, EmberInput.code)))(TestPages.of)

  // Its states are of use for as long as it runs.
  Remote.install(info, RemoteSettings().setName("brief").setPath("/brief").setAnonymous(true).setGrace(1.second).setHiddenFor(1.second).setFormMapper(TestForms.mapper))(TestPages.of)

  Remote.install(info, RemoteSettings().setName("resting").setPath("/resting").setAnonymous(true).setSecret(TestServer.Secret).setIdleFor(2.seconds).setFormMapper(TestForms.mapper).addIslands(TestIslands.code))(TestPages.of)

  val shop: RemotePages =
    Remote.install(info, RemoteSettings().setName("shop").setPath(Shop.Home).setSecret(TestServer.Secret).setScopes(RemoteCdi(TestServer.container)))(Shop.of(TestServer.container))

  val forUsers: RemotePages =
    Remote.install(info, closed(RemoteSettings().setTitle("Closed").setSecret(TestServer.Secret).setUser(_.getSession(false).flatMap(_.getAttribute("user")).map(_.toString))))(TestPages.of)

  private val manager: DeploymentManager = {
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    manager
  }

  private val server    = HttpServer.builder.addHttpListener(port, "127.0.0.1").setHandler(manager.start()).build()
  private val listeners = Await.result(server.start(), 10.seconds)

  val address: String = s"127.0.0.1:${listeners.head.address.port}"

  /** How many of the pages for all and of those for users are built and not unmounted. */
  def living: Int = TestPages.living(listeners.head.address.port).get

  def stopDeployment(): Unit = manager.stop()

  def stop(): Unit = {
    manager.stop()
    val _ = Await.ready(Future.successful(server.stop()), 10.seconds)
  }
}

object TestServer {
  final val Secret = "the secret of the tests, and of nobody else"

  private[tests] val container = SeContainerInitializer().initialize()

  /** The server of the browser checks: its port, and the program of `/client`. It stops when its input ends. */
  def main(args: Array[String]): Unit = {
    val server = new TestServer(args.headOption.fold(0)(_.toInt), client = args.lift(1).map(Path.of(_)))
    System.out.println(s"listening ${server.address}")
    System.out.flush()
    while (System.in.read() >= 0) ()
    server.stop()
    System.exit(0)
  }
}
