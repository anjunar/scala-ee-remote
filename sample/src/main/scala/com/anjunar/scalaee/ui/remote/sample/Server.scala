package com.anjunar.scalaee.ui.remote.sample

import com.anjunar.scalaee.annotation.Priority
import com.anjunar.scalaee.cdi.context.ApplicationScoped
import com.anjunar.scalaee.cdi.event.{Observes, Shutdown}
import com.anjunar.scalaee.cdi.inject.{Instance, Produces, Singleton}
import com.anjunar.scalaee.cdi.se.SeContainerInitializer
import com.anjunar.scalaee.reflection.{Reflection, TypeToken}
import com.anjunar.scalaee.servlet.cdi.{DeploymentCustomizer, ServerStartup, ServletCdiExtension}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets}
import com.anjunar.scalaee.servlet.http.{HttpFilter, HttpServlet, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.servlet.{Authentication, DispatcherType, FilterChain}
import com.anjunar.scalaee.ui.remote.cdi.{RemoteCdi, RemoteCdiHandshake}
import com.anjunar.scalaee.ui.remote.forms.RemoteForms
import com.anjunar.scalaee.ui.component.UiEnvironment
import com.anjunar.scalaee.ui.html.Html
import com.anjunar.scalaee.ui.remote.{EncryptedStates, RemoteClient, RemoteEndpoint, RemoteFiles, RemoteSettings, RemoteUi, Waking}
import com.anjunar.scalaee.ui.ssr.UiServer
import com.anjunar.scalaee.websocket.ServerEndpoint
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

/** The pages that are open, and the first answer of each. */
trait Pages {
  def ui: RemoteUi
  def first(url: String, request: HttpServletRequest): String

  /** Those for everybody. */
  def front: RemoteUi
  def firstOfFront: String
}

@ApplicationScoped class OpenPages(container: Instance[Any]) extends Pages {
  private val cdi = new RemoteCdi(container)

  val ui: RemoteUi = new RemoteUi(visit => new Office(visit.url, visit.environment), OpenPages.settings.withScope(cdi))

  def first(url: String, request: HttpServletRequest): String = {
    val scope       = cdi.first(request)
    val environment = scope.environment(UiServer.environment())
    val page        = new Office(url, environment)
    scope.provide(page)
    try document(page, environment)
    finally scope.close()
  }

  val front: RemoteUi = new RemoteUi(_ => new Front(Waking.AtOnce))

  def firstOfFront: String = document(new Front(front.waking(isSignedIn = false)), UiServer.environment())

  private def document(page: Html, environment: UiEnvironment): String =
    "<!doctype html>" + Await.result(UiServer.renderToStringAsync(environment)(page)(using environment.executionContext), 10.seconds)

  /** Before the server stops, which has priority 0: a page that ends gives its browser what the next one needs. */
  def stop(@Observes @Priority(-1) event: Shutdown): Unit = {
    ui.close()
    front.close()
  }
}

private object OpenPages {

  /** What was entered and not saved outlives the page. The secret for that is made with the first start. */
  private val states = new RemoteForms(EncryptedStates.in(Path.of(System.getProperty("office.secret", "target/office.key"))))

  val settings: RemoteSettings = RemoteSettings.default.withFiles("/files").withStates(states)
}

/** Where a browser is connected to its page. */
@ServerEndpoint(value = "/ui", configurator = classOf[RemoteCdiHandshake])
class UiEndpoint(pages: Pages) extends RemoteEndpoint(pages.ui)

@ServerEndpoint(Front.Socket)
class FrontEndpoint(pages: Pages) extends RemoteEndpoint(pages.front)

/** Who is signed in, as any application of servlets has it: a form, and the session. Nobody else gets further than here, but to the
  * front page.
  */
private object SignIn extends HttpFilter {
  private val User = "user"

  override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit =
    request.getSession(false).flatMap(_.getAttribute(User)).map(_.toString) match {
      case Some(user) =>
        request.setAuthentication(Authentication(user, Authentication.FormAuth, Set("staff")))
        chain.doFilter(request, response)
      case None if isForAll(request.servletPath) => chain.doFilter(request, response)
      case None if request.method == "POST" && request.servletPath == "/sign-in" =>
        request.getSession().setAttribute(User, request.getParameter("user").filter(_.nonEmpty).getOrElse("somebody"))
        response.sendRedirect("/")
      case None if request.getHeader("Upgrade").exists(_.equalsIgnoreCase("websocket")) => response.sendError(HttpServletResponse.SC_FORBIDDEN)
      case None =>
        response.contentType = "text/html; charset=utf-8"
        response.setHeader("Cache-Control", "no-store")
        response.writer.write(
          """<!doctype html><html lang="en"><title>Sign in</title><form method="post" action="/sign-in"><label>Name <input name="user" autofocus></label> <button>Sign in</button></form></html>"""
        )
    }

  private def isForAll(path: String): Boolean = path == Front.Address || path == Front.Socket || path == s"/${RemoteClient.fileName}"
}

/** The first answer of each page, the program that takes over from there, and that of an island. */
private final class Documents(pages: Pages) extends HttpServlet {
  private val stars = new String(getClass.getResourceAsStream(Office.StarsAddress).readAllBytes, UTF_8)

  override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit =
    if (request.servletPath == s"/${RemoteClient.fileName}") {
      response.contentType = "text/javascript; charset=utf-8"
      response.setHeader("Cache-Control", "public, max-age=31536000, immutable")
      response.writer.write(RemoteClient.source)
    } else if (request.servletPath == Office.StarsAddress) {
      response.contentType = "text/javascript; charset=utf-8"
      response.writer.write(stars)
    } else if (request.servletPath == Front.Address) {
      response.contentType = "text/html; charset=utf-8"
      // It is the same for everybody, and has no secret of anybody's.
      response.setHeader("Cache-Control", "public, max-age=60")
      response.writer.write(pages.firstOfFront)
    } else {
      response.contentType = "text/html; charset=utf-8"
      response.setHeader("Cache-Control", "no-store")
      response.writer.write(pages.first(request.requestURI + request.queryString.fold("")("?" + _), request))
    }
}

@Singleton class OfficeDeployment(pages: Pages) extends DeploymentCustomizer {
  def customize(info: DeploymentInfo): Unit = {
    info.addFilter(Servlets.filter("sign-in", SignIn).setAsyncSupported(true))
    info.addFilterUrlMapping("sign-in", "/*", DispatcherType.Request)
    info.addServlet(Servlets.servlet("documents", new Documents(pages)).addMapping("/"))
    val files = new RemoteFiles(pages.ui)
    info.addServlet(Servlets.servlet("files", files).addMapping(files.mapping))
    val _ = WebSocketDeploymentInfo().addEndpoint(Reflection.of[UiEndpoint]).addEndpoint(Reflection.of[FrontEndpoint]).install(info)
  }
}

/** Where the server listens: at port 8080, or at the one of the system property `office.port`, 0 being a free one. */
@Singleton class OfficeStart {
  @Produces @Singleton def startup: ServerStartup = ServerStartup(host = "127.0.0.1", port = sys.props.get("office.port").fold(8080)(_.toInt))
}

/** The office on a server of its own. */
final class Server {
  private val container = SeContainerInitializer().initialize()

  val address: String = {
    val running = container.beanManager.getExtension[ServletCdiExtension].running.get
    s"http://127.0.0.1:${running.listeners.head.address.port}"
  }

  /** The application's bean of this type. */
  def bean[T: TypeToken]: T = container.select[T].get

  def stop(): Unit = container.close()
}

object Server {

  /** Runs until the input ends. */
  def main(args: Array[String]): Unit = {
    val server = new Server
    println(s"The office is open: ${server.address}")
    while (System.in.read() >= 0) ()
    server.stop()
  }
}
