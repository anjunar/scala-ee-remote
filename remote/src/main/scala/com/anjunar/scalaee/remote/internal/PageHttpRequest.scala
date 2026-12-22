package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.http.Cookie
import com.anjunar.scalaee.http.spi.Scheduler
import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.servlet.*
import com.anjunar.scalaee.servlet.http.*

import java.io.{BufferedReader, StringReader}
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*

/** The request that a page belongs to (docs/ARCHITECTURE.md 7.3), for everything that asks a servlet request who is there,
  * which language they want or which host they called: the address and the query are the page's, the rest is what the
  * browser sent when it connected.
  *
  * That request is over, and its object the container's, so that this one is made of what was read in time. It has no body,
  * and there is no response: what needs one says so.
  */
private[remote] final class PageHttpRequest(from: PageHttpRequest.Arrival, address: String) extends HttpServletRequest {
  private val path                           = address.takeWhile(char => char != '?' && char != '#')
  private val attributes                     = new ConcurrentHashMap[String, Any](from.attributes.asJava)
  private lazy val parameters                = PageHttpRequest.parameters(queryString.getOrElse(""))
  private val authenticated                  = from.authentication
  @volatile private var encoding             = Option.empty[String]

  private def notHere(what: String): Nothing =
    throw new IllegalStateException(s"The request of a remote page has no $what: the page goes on after it, over a WebSocket.")

  def method: String                         = "GET"
  def requestURI: String                     = path
  def requestURL: String                     = from.origin + path
  def contextPath: String                    = from.contextPath
  def servletPath: String                    = PageHttpRequest.decoded(path.stripPrefix(from.contextPath))
  def pathInfo: Option[String]               = None
  def queryString: Option[String]            = Some(address.takeWhile(_ != '#').drop(path.length + 1)).filter(_.nonEmpty)
  def httpServletMapping: HttpServletMapping = from.mapping

  def getHeader(name: String): Option[String]   = getHeaders(name).headOption
  def getHeaders(name: String): Seq[String]     = from.headers.collect { case (known, value) if known.equalsIgnoreCase(name) => value }
  def headerNames: Seq[String]                  = from.headers.map(_._1).distinctBy(_.toLowerCase)
  def getIntHeader(name: String): Option[Int]   = getHeader(name).map(_.toInt)
  def getDateHeader(name: String): Option[Long] = from.dates(name)
  def cookies: Seq[Cookie]                      = from.cookies

  def authentication: Option[Authentication]                  = authenticated
  def userPrincipal: Option[UserPrincipal]                    = authenticated.map(_.principal).orElse(from.principal)
  def remoteUser: Option[String]                              = userPrincipal.map(_.name)
  def authType: Option[String]                                = authenticated.map(_.authType)
  def isUserInRole(role: String): Boolean                     = authenticated.exists(known => role == "**" || (role != "*" && known.isUserInRole(role)))
  def setAuthentication(authentication: Authentication): Unit = notHere("sign-in")
  def logout(): Unit                                          = notHere("sign-out, but its session can be invalidated, which ends all pages")

  def getSession(create: Boolean): Option[HttpSession] = from.session
  def getSession(): HttpSession                        = from.session.getOrElse(notHere("session, and cannot begin one"))
  def changeSessionId(): String                        = notHere("response that could tell the browser the session's new id")
  def requestedSessionId: Option[String]               = from.requestedSessionId
  def isRequestedSessionIdValid: Boolean               = from.session.exists(RemoteFilter.isAlive)
  def isRequestedSessionIdFromCookie: Boolean          = from.isSessionFromCookie

  def getAttribute(name: String): Option[Any]      = Option(attributes.get(name))
  def attributeNames: Seq[String]                  = attributes.keys.asScala.toSeq.sorted
  def setAttribute(name: String, value: Any): Unit = if (value == null) removeAttribute(name) else { val _ = attributes.put(name, value) }
  def removeAttribute(name: String): Unit          = { val _ = attributes.remove(name) }

  def characterEncoding: Option[String]            = encoding
  def setCharacterEncoding(encoding: String): Unit = this.encoding = Some(encoding)
  def contentLength: Option[Long]                  = None
  def contentType: Option[String]                  = None
  def inputStream: ServletInputStream              = PageHttpRequest.nothing()
  def reader: BufferedReader                       = new BufferedReader(new StringReader(""))
  def isBodyBuffered: Boolean                      = true
  def parts: Seq[Part]                             = Nil
  def getPart(name: String): Option[Part]          = None
  def trailerFields: Map[String, String]           = Map.empty
  def isTrailerFieldsReady: Boolean                = true

  def getParameter(name: String): Option[String]    = getParameterValues(name).headOption
  def parameterNames: Seq[String]                   = parameters.map(_._1).distinct
  def getParameterValues(name: String): Seq[String] = parameters.collect { case (`name`, value) => value }
  def parameterMap: Map[String, Seq[String]]        = parameters.groupMap(_._1)(_._2)

  def protocol: String                     = from.protocol
  def scheme: String                       = from.scheme
  def serverName: String                   = from.serverName
  def serverPort: Int                      = from.serverPort
  def remoteAddr: String                   = from.remoteAddr
  def remotePort: Int                      = from.remotePort
  def localAddr: String                    = from.localAddr
  def localPort: Int                       = from.localPort
  def locale: LanguageTag                  = from.locales.head
  def locales: Seq[LanguageTag]            = from.locales
  def isSecure: Boolean                    = from.isSecure
  def servletContext: ServletContext       = from.servletContext
  def dispatcherType: DispatcherType       = DispatcherType.Request
  def requestId: String                    = from.requestId
  def protocolRequestId: String            = from.protocolRequestId
  def servletConnection: ServletConnection = from.connection
  def scheduler: Scheduler                 = from.scheduler

  def getRequestDispatcher(path: String): Option[RequestDispatcher]                       = None
  def startAsync(): AsyncContext                                                         = notHere("response")
  def startAsync(request: ServletRequest, response: ServletResponse): AsyncContext       = notHere("response")
  def isAsyncStarted: Boolean                                                            = false
  def isAsyncSupported: Boolean                                                          = false
  def asyncContext: AsyncContext                                                         = notHere("response")
  def upgrade[T <: HttpUpgradeHandler](handlerClass: ClassDescriptor[T]): T              = notHere("connection to give away")

  override def toString: String = s"PageHttpRequest($path)"
}

private[remote] object PageHttpRequest {

  /** What the browser sent when it connected, read while the request was there. */
  final class Arrival(request: HttpServletRequest) {
    val contextPath: String                    = request.contextPath
    val mapping: HttpServletMapping            = request.httpServletMapping
    // The connection's own headers are the WebSocket's.
    val headers: Seq[(String, String)]         =
      request.headerNames.filterNot(isConnection).flatMap(name => request.getHeaders(name).map(name -> _))
    private val written                        = headers.map(_._1.toLowerCase).distinct.filter(name => name == "date" || name.startsWith("if-"))
      .flatMap(name => try request.getDateHeader(name).map(name -> _) catch { case _: IllegalArgumentException => None }).toMap
    def dates(name: String): Option[Long]      = written.get(name.toLowerCase)
    val cookies: Seq[Cookie]                   = request.cookies
    val authentication: Option[Authentication] = request.authentication
    val principal: Option[UserPrincipal]       = request.userPrincipal
    val session: Option[HttpSession]           = request.getSession(false)
    val requestedSessionId: Option[String]     = request.requestedSessionId
    val isSessionFromCookie: Boolean           = request.isRequestedSessionIdFromCookie
    val attributes: Map[String, Any]           = request.attributeNames.flatMap(name => request.getAttribute(name).map(name -> _)).toMap
    val protocol: String                       = request.protocol
    val scheme: String                         = request.scheme
    val serverName: String                     = request.serverName
    val serverPort: Int                        = request.serverPort
    val origin: String                         = request.requestURL.stripSuffix(request.requestURI)
    val remoteAddr: String                     = request.remoteAddr
    val remotePort: Int                        = request.remotePort
    val localAddr: String                      = request.localAddr
    val localPort: Int                         = request.localPort
    val locales: Seq[LanguageTag]              = request.locales
    val isSecure: Boolean                      = request.isSecure
    val servletContext: ServletContext         = request.servletContext
    val requestId: String                      = request.requestId
    val protocolRequestId: String              = request.protocolRequestId
    val connection: ServletConnection          = request.servletConnection
    val scheduler: Scheduler                   = request.scheduler
  }

  private def isConnection(name: String): Boolean = {
    val lower = name.toLowerCase
    lower == "connection" || lower == "upgrade" || lower.startsWith("sec-websocket-")
  }

  private def decoded(path: String): String =
    try URLDecoder.decode(path.replace("+", "%2B"), UTF_8)
    catch { case _: IllegalArgumentException => path }

  private def parameters(query: String): Seq[(String, String)] =
    query.split('&').toSeq.filter(_.nonEmpty).map { pair =>
      val name = pair.takeWhile(_ != '=')
      (form(name), form(pair.drop(name.length + 1)))
    }

  private def form(text: String): String =
    try URLDecoder.decode(text, UTF_8)
    catch { case _: IllegalArgumentException => text }

  private def nothing(): ServletInputStream = new ServletInputStream {
    def read(): Int                                   = -1
    def isFinished: Boolean                           = true
    def isReady: Boolean                              = true
    def setReadListener(listener: ReadListener): Unit = throw new IllegalStateException("The request of a remote page is over.")
  }
}
