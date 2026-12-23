package com.anjunar.scalaee.ui.remote.cdi

import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpServletRequestWrapper}

import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8

/** The request that a page is, for everything that asks one who is there, which language they want or which host they
  * called: the address and the parameters are the page's, all else is of the request with which the browser connected.
  * That one is over: there is no body to read, and no response that could begin a session.
  */
private final class PageRequest(connected: HttpServletRequest, url: String) extends HttpServletRequestWrapper(connected) {
  private val path            = url.takeWhile(char => char != '?' && char != '#')
  private lazy val parameters = PageRequest.parameters(queryString.getOrElse(""))

  override def requestURI: String          = path
  override def requestURL: String          = super.requestURL.stripSuffix(super.requestURI) + path
  override def servletPath: String         = PageRequest.decoded(path.stripPrefix(contextPath).replace("+", "%2B"))
  override def pathInfo: Option[String]    = None
  override def queryString: Option[String] = Some(url.takeWhile(_ != '#').drop(path.length + 1)).filter(_.nonEmpty)

  override def getParameter(name: String): Option[String]    = getParameterValues(name).headOption
  override def getParameterValues(name: String): Seq[String] = parameterMap.getOrElse(name, Nil)
  override def parameterNames: Seq[String]                   = parameters.map(_._1).distinct
  override def parameterMap: Map[String, Seq[String]]        = parameters.groupMap(_._1)(_._2)

  override def toString: String = s"PageRequest($path)"
}

private object PageRequest {

  private def parameters(query: String): Seq[(String, String)] =
    query.split('&').toSeq.filter(_.nonEmpty).map { pair =>
      val name = pair.takeWhile(_ != '=')
      decoded(name) -> decoded(pair.drop(name.length + 1))
    }

  /** What is no code stays as it is. */
  private def decoded(text: String): String =
    try URLDecoder.decode(text, UTF_8)
    catch { case _: IllegalArgumentException => text }
}
