package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.cdi.se.SeContainerInitializer
import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.remote.cdi.RemoteCdi
import com.anjunar.scalaee.remote.ember.EmberInput
import com.anjunar.scalaee.remote.{Remote, RemotePages, RemoteSettings, Waking}
import com.anjunar.scalaee.servlet.{Authentication, DispatcherType, FilterChain}
import com.anjunar.scalaee.servlet.cdi.ServletCdi
import com.anjunar.scalaee.servlet.container.{DeploymentManager, Servlets}
import com.anjunar.scalaee.servlet.http.{HttpFilter, HttpServlet, HttpServletRequest, HttpServletResponse}

import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.concurrent.{Await, Future}
import scala.jdk.CollectionConverters.*

/** The server of the tests, with its applications: `/shop`, a whole one with CDI, `/open`, for everybody, `/brief`, which
  * waits for nobody long, `/resting`, whose users have to do something, `/asleep`, whose pages wait for their user, `/full`,
  * which has room for one page, and `/`, for who is signed in. The pages of the others come alive at once. A `GET` of `/login?user=ada` signs in, `/logout` ends the session. `/client` is a page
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
      if (request.servletPath == "/heap") response.writer.write(TestServer.heap())
      else response.writer.write(s"${forAll.size} ${forAll.connected} ${forUsers.size} ${forUsers.connected} ${living}")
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
      if (request.servletPath == TestServer.Styles) {
        response.contentType = "text/css;charset=UTF-8"
        response.writer.write(TestTables.Styles)
      } else if (client.isEmpty) response.sendError(404)
      else if (request.servletPath == "/client.js") {
        response.contentType = "text/javascript;charset=UTF-8"
        response.writer.write(Files.readString(client.get))
      } else {
        response.contentType = "text/html;charset=UTF-8"
        val styles = if (request.requestURI == "/shell/document") "'self' 'unsafe-inline'" else "'self'" // Ember's own
        response.setHeader("Content-Security-Policy", s"default-src 'self'; style-src $styles")
        response.writer.write(
          """<!doctype html><html lang="en"><head><title data-ui-head="title">Client</title><link rel="stylesheet" href="/test.css"></head><body><div id="root"></div><script type="module" src="/client.js"></script></body></html>"""
        )
      }
  }

  info.addServlet(Servlets.servlet("sessions", Sessions).addMappings("/login", "/logout", "/count", "/heap"))
  info.addServlet(Servlets.servlet("client", Client).addMappings("/client", "/shell/*", "/client.js", TestServer.Styles))

  info.addServlet(Servlets.servlet("pictures", TestDocuments.Pictures).addMappings("/pictures", "/pictures/*"))
  info.addServlet(Servlets.servlet("who", Who).addMapping("/who"))
  info.addFilter(Servlets.filter("sign-in", SignIn).setAsyncSupported(true))
  info.addFilterUrlMapping("sign-in", "/*", DispatcherType.Request)

  val forAll: RemotePages =
    Remote.install(info, open(TestServer.settings("open").setPath("/open").setAnonymous(true).setTitle("Open").setSecret(TestServer.Secret).setFormMapper(TestForms.mapper).addIslands(TestIslands.code)))(TestPages.of)

  // Apart from the others, whose documents have a stricter policy.
  Remote.install(info, TestServer.settings("editors").setPath("/editors").setAnonymous(true).setSecret(TestServer.Secret).addIslands(EmberInput.code))(TestPages.of)

  // Its states are of use for as long as it runs.
  Remote.install(info, TestServer.settings("brief").setPath("/brief").setAnonymous(true).setGrace(1.second).setHiddenFor(1.second).setFormMapper(TestForms.mapper))(TestPages.of)

  Remote.install(info, TestServer.settings("resting").setPath("/resting").setAnonymous(true).setSecret(TestServer.Secret).setIdleFor(2.seconds).setFormMapper(TestForms.mapper).addIslands(TestIslands.code))(TestPages.of)

  // `wake=touch` in the address is for a page that waits until it is touched, `wake=never` for one that does not come alive.
  val asleep: RemotePages =
    Remote.install(info, TestServer.sleeping("asleep").setIdleForAnonymous(2.seconds).setCacheFor(1.minute).setWaking { page =>
      if (page.address.contains("wake=touch")) Waking.OnTouch else if (page.address.contains("wake=never")) Waking.Never else Waking.byVisitor(page)
    }.addIslands(TestIslands.code))(TestPages.of)

  val full: RemotePages = Remote.install(info, TestServer.sleeping("full").setMaxPages(1))(TestPages.of)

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
  final val Styles = "/test.css"

  /** For the load runs: the bytes in use after a collection, the processor time so far in milliseconds, the time of all
    * collections so far, and the threads of the system's.
    */
  private def heap(): String = {
    (1 to 3).foreach(_ => System.gc())
    val memory = ManagementFactory.getMemoryMXBean
    val system = ManagementFactory.getOperatingSystemMXBean.asInstanceOf[com.sun.management.OperatingSystemMXBean]
    val pauses = ManagementFactory.getGarbageCollectorMXBeans.asScala.map(_.getCollectionTime).sum
    s"${memory.getHeapMemoryUsage.getUsed} ${system.getProcessCpuTime / 1000000} $pauses ${ManagementFactory.getThreadMXBean.getThreadCount}"
  }

  private def settings(name: String): RemoteSettings = RemoteSettings().setName(name).addStyles(Styles).setWaking(_ => Waking.AtOnce)

  private def sleeping(name: String): RemoteSettings =
    settings(name).setPath(s"/$name").setAnonymous(true).setSecret(Secret).setWaking(Waking.byVisitor).setFormMapper(TestForms.mapper)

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
