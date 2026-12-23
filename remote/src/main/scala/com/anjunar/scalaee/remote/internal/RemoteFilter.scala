package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.remote.RemotePages
import com.anjunar.scalaee.servlet.{DispatcherType, FilterChain, ServletContextEvent, ServletContextListener}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets, Source}
import com.anjunar.scalaee.servlet.http.*
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

import scala.collection.immutable.ListMap

/** What a deployment answers under `/_remote` (docs/ARCHITECTURE.md 4.4), for all its applications: the player's files, and
  * for each application the start of a page and the WebSocket's handshake, which only passes here.
  */
private[remote] final class RemoteFilter extends HttpFilter {
  private var applications = ListMap.empty[String, RemotePages]
  private var files        = Seq(PlayerFiles.player, PlayerFiles.styles)
  private var hasSocket    = false

  def add(info: DeploymentInfo, pages: RemotePages): Unit = {
    val name = pages.settings.name
    require(!applications.contains(name), s"Two remote applications of a deployment are named '$name'; RemoteSettings.setName tells them apart.")
    applications = applications.updated(name, pages)
    pages.settings.islands.foreach { code =>
      // Two applications may have the same ones, and none another's under its name.
      val others = applications.values.flatMap(_.settings.islands).filter(other => other.name == code.name && (other ne code))
      require(others.isEmpty, s"The deployment has two codes of islands with the name '${code.name}'.")
      files = files ++ code.files.filterNot(files.contains)
    }
    pages.settings.webSockets match {
      case Some(own) =>
        requireNoSocket(info)
        own.addEndpoint(Reflection.of[RemoteSocket])
        hasSocket = true
      case None if !hasSocket =>
        requireNoSocket(info)
        // A page ends with its session by itself, and says so.
        WebSocketDeploymentInfo().addEndpoint(Reflection.of[RemoteSocket]).setCloseWithSession(false).install(info)
        hasSocket = true
      case None => ()
    }
  }

  private def requireNoSocket(info: DeploymentInfo): Unit =
    if (!hasSocket && info.filters.exists(_.name == "scala-ee-websocket"))
      throw new IllegalStateException(
        "The deployment has WebSocket endpoints already. Give them to RemoteSettings.setWebSockets, and install them after Remote."
      )

  override protected def doFilter(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit = {
    val path = (request.servletPath + request.pathInfo.getOrElse("")).stripPrefix(RemoteFilter.Prefix).stripPrefix("/")
    path.split('/') match {
      case Array(asked)          =>
        files.find(_.isMeant(asked)) match {
          case Some(file) => file.serve(asked, request, response)
          case None       => response.sendError(HttpServletResponse.SC_NOT_FOUND)
        }
      case Array(name, "start")  => serving(name, request, response)(sendStart(_, _, request, response))
      case Array(name, "alive")  =>
        // Whoever asks has a session, and that he asked is what it is for: a WebSocket's messages do not count for it.
        serving(name, request, response) { (_, _) =>
          response.setHeader("Cache-Control", "no-store")
          response.status = HttpServletResponse.SC_NO_CONTENT
        }
      case Array(name, "file", page, file) =>
        serving(name, request, response)(onPage(_, _, page, response)(_.give(file, request, response)))
      case Array(name, "upload", page, file) =>
        serving(name, request, response)(onPage(_, _, page, response)(_.take(file, request, response)))
      case Array(name, "socket") if !asksForWebSocket(request) =>
        response.setHeader("Upgrade", "websocket")
        response.sendError(RemoteFilter.UpgradeRequired)
      case Array(name, "socket") => serving(name, request, response)(pass(_, _, request, response, chain))
      case _                     => response.sendError(HttpServletResponse.SC_NOT_FOUND)
    }
  }

  private def serving(name: String, request: HttpServletRequest, response: HttpServletResponse)(answer: (RemotePages, Owner) => Unit): Unit =
    applications.get(name) match {
      case None        => response.sendError(HttpServletResponse.SC_NOT_FOUND)
      case Some(pages) =>
        pages.owner(request) match {
          case None        => response.sendError(HttpServletResponse.SC_FORBIDDEN)
          case Some(owner) => answer(pages, owner)
        }
    }

  private def onPage(pages: RemotePages, owner: Owner, page: String, response: HttpServletResponse)(does: RemotePage => Unit): Unit =
    pages.find(page, owner) match {
      case None        => response.sendError(HttpServletResponse.SC_NOT_FOUND)
      case Some(found) => does(found)
    }

  private def sendStart(pages: RemotePages, owner: Owner, request: HttpServletRequest, response: HttpServletResponse): Unit =
    if (request.method != "GET") response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED)
    else {
      response.contentType = "application/json"
      response.setHeader("Cache-Control", "no-store")
      response.setHeader("X-Content-Type-Options", "nosniff")
      response.writer.write(pages.start(request, owner))
    }

  private def asksForWebSocket(request: HttpServletRequest): Boolean =
    request.getHeaders("Upgrade").flatMap(_.split(',')).exists(_.trim.equalsIgnoreCase("websocket"))

  private def pass(pages: RemotePages, owner: Owner, request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain): Unit = {
    val caller = new RemoteHandshake.Caller(pages, owner, new PageHttpRequest.Arrival(request), pages.settings.scopes.arrive(request))
    val taker  = RemoteHandshake.taker.get
    if (taker != null) {
      taker(caller)
      response.status = HttpServletResponse.SC_NO_CONTENT
    } else {
      RemoteHandshake.caller.set(caller)
      try chain.doFilter(request, response)
      finally RemoteHandshake.caller.remove()
    }
  }

  /** The applications, for the test kit. */
  def pages: Seq[RemotePages] = applications.values.toSeq

  private val listener = new HttpSessionListener with ServletContextListener {
    override def sessionDestroyed(event: HttpSessionEvent): Unit =
      RemoteFilter.nameOf(event.session).foreach(name => applications.values.foreach(_.end(name)))
    override def contextDestroyed(event: ServletContextEvent): Unit = applications.values.foreach(_.stop())
  }
}

private[remote] object RemoteFilter {
  final val Prefix = "/_remote"
  final val Name   = "scala-ee-remote"

  private final val UpgradeRequired = 426

  /** The deployment's, or a new one. */
  def of(info: DeploymentInfo): RemoteFilter =
    info.filters.find(_.name == Name).map(_.source) match {
      case Some(Source.Factory(factory)) => factory.createInstance().instance.asInstanceOf[RemoteFilter]
      case _                             =>
        val filter = new RemoteFilter
        info.addFilter(Servlets.filter(Name, filter).setAsyncSupported(true))
        info.addFilterUrlMapping(Name, s"$Prefix/*", DispatcherType.Request)
        info.addListener(Servlets.listener(filter.listener))
        filter
    }

  private final val SessionKey = "com.anjunar.scalaee.remote.owner"

  def isAlive(session: HttpSession): Boolean =
    try { val _ = session.getAttribute(SessionKey); true }
    catch { case _: IllegalStateException => false }

  /** What a session is called here, if it has had to do with a page. It is no secret of the session's and stays when the
    * session's id changes.
    */
  def nameOf(session: HttpSession): Option[String] = session.getAttribute(SessionKey).map(_.toString)

  def nameFor(session: HttpSession): String = nameOf(session).getOrElse(synchronized {
    nameOf(session).getOrElse {
      val name = RemoteRandom.name()
      session.setAttribute(SessionKey, name)
      name
    }
  })
}
