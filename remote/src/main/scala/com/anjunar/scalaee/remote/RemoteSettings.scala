package com.anjunar.scalaee.remote

import com.anjunar.scalaee.servlet.http.HttpServletRequest
import com.anjunar.scalaee.ui.component.UiErrorHandler
import com.anjunar.scalaee.ui.i18n.I18nRuntime
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

import java.nio.file.Path
import scala.concurrent.duration.*

/** How an application's pages run on the server (docs/ARCHITECTURE.md 4.1), after the family's deployment descriptions:
  * built before `Remote.install` and not changed afterwards.
  */
final class RemoteSettings {

  /** Tells the applications of one deployment apart; a part of the addresses under `/_remote`. */
  var name: String = "app"

  /** Where the application is, below the context path: this address and everything below it. `/` is what nobody else
    * serves.
    */
  var path: String = "/"

  /** Whether the application has documents of its own, at `path`. One that is only shown within an application of the
    * browser's has none, and that one's server keeps all its addresses.
    */
  var documents: Boolean = true

  /** The document around the page, for a browser that begins. */
  var document: RemoteDocument => String = _.html

  /** The document's title, until the page sets one. */
  var title: String = ""

  /** The addresses of the application's style sheets, for the document. */
  var styles: Seq[String] = Seq.empty

  /** Who is signed in: whoever the authentication in front of the application says. */
  var user: HttpServletRequest => Option[String] = _.remoteUser

  /** Whether a page opens for somebody who is not signed in. It costs memory for every visitor. */
  var anonymous: Boolean = false

  /** How long a page waits for its browser to come back. */
  var grace: FiniteDuration = 60.seconds

  /** The pages one browser may have open. */
  var maxPagesPerSession: Int = 20

  /** The pages this application may have open. */
  var maxPages: Int = 10000

  /** The nodes a page may have. One that shows more ends. */
  var maxNodes: Int = 50000

  /** What a browser may say in a second, on the average. One that says more is heard later. */
  var maxMessagesPerSecond: Int = 200

  /** The bytes of a file that a user sends, for a `FileUpload` that does not say otherwise. The deployment's
    * `maxEntitySize` is a limit as well.
    */
  var maxFileSize: Long = 10L * 1024 * 1024

  /** The bytes of all files of its user's that a page has at the same time. */
  var maxFilesSize: Long = 100L * 1024 * 1024

  /** Where those files are meanwhile, the system's directory for such files if nobody says otherwise. */
  var directory: Option[Path] = None

  /** How long a page may be busy with one thing before the log says so. */
  var busyWarning: FiniteDuration = 10.seconds

  /** What the pages run in, a container's contexts for one: `RemoteCdi` of `scala-ee-remote-cdi`. */
  var scopes: RemoteScopes = RemoteScopes.None

  /** The page's texts: for the document's language, or for the one that the address names. */
  var i18n: PageRequest => I18nRuntime = _ => I18nRuntime.Identity

  /** The player's texts by language. The document has the first of these languages that the browser wants, else the first
    * one.
    */
  var texts: Map[String, RemoteTexts] = RemoteTexts.Default

  /** Takes what goes wrong in a page; `None` writes it to the log `com.anjunar.scalaee.remote`. The user sees that
    * something has not worked either way.
    */
  var errors: Option[UiErrorHandler] = None

  /** For development: how much later everything arrives, there and back, as on a slow connection. */
  var latency: FiniteDuration = Duration.Zero

  /** The deployment's own WebSocket endpoints, if it has some. Remote adds its own to them, and the application installs
    * them after it, since a deployment has one list of them.
    */
  var webSockets: Option[WebSocketDeploymentInfo] = None

  def setName(name: String): RemoteSettings                                = { this.name = name; this }
  def setPath(path: String): RemoteSettings                                = { this.path = path; this }
  def setDocuments(documents: Boolean): RemoteSettings                     = { this.documents = documents; this }
  def setDocument(document: RemoteDocument => String): RemoteSettings      = { this.document = document; this }
  def setTitle(title: String): RemoteSettings                              = { this.title = title; this }
  def addStyles(addresses: String*): RemoteSettings                        = { styles = styles ++ addresses; this }
  def setUser(user: HttpServletRequest => Option[String]): RemoteSettings  = { this.user = user; this }
  def setAnonymous(anonymous: Boolean): RemoteSettings                     = { this.anonymous = anonymous; this }
  def setGrace(grace: FiniteDuration): RemoteSettings                      = { this.grace = grace; this }
  def setMaxPagesPerSession(pages: Int): RemoteSettings                    = { maxPagesPerSession = pages; this }
  def setMaxPages(pages: Int): RemoteSettings                              = { maxPages = pages; this }
  def setMaxNodes(nodes: Int): RemoteSettings                              = { maxNodes = nodes; this }
  def setMaxMessagesPerSecond(messages: Int): RemoteSettings               = { maxMessagesPerSecond = messages; this }
  def setMaxFileSize(bytes: Long): RemoteSettings                          = { maxFileSize = bytes; this }
  def setMaxFilesSize(bytes: Long): RemoteSettings                         = { maxFilesSize = bytes; this }
  def setDirectory(directory: Path): RemoteSettings                        = { this.directory = Some(directory); this }
  def setBusyWarning(after: FiniteDuration): RemoteSettings                = { busyWarning = after; this }
  def setScopes(scopes: RemoteScopes): RemoteSettings                      = { this.scopes = scopes; this }
  def setI18n(i18n: PageRequest => I18nRuntime): RemoteSettings            = { this.i18n = i18n; this }
  def setTexts(texts: Map[String, RemoteTexts]): RemoteSettings            = { this.texts = texts; this }
  def setErrors(errors: UiErrorHandler): RemoteSettings                    = { this.errors = Some(errors); this }
  def setLatency(latency: FiniteDuration): RemoteSettings                  = { this.latency = latency; this }
  def setWebSockets(webSockets: WebSocketDeploymentInfo): RemoteSettings   = { this.webSockets = Some(webSockets); this }

  private[remote] def check(): Unit = {
    require(name.matches("[A-Za-z0-9_-]+"), s"The name of a remote application is letters, digits, - and _, not '$name'.")
    require(path.startsWith("/") && (path == "/" || !path.endsWith("/")), s"The path of a remote application begins with / and does not end with one, unlike '$path'.")
    require(texts.nonEmpty, "The player needs its texts in one language at least.")
    require(grace > Duration.Zero && busyWarning > Duration.Zero && latency >= Duration.Zero, "A time cannot be negative.")
    require(maxPages > 0 && maxPagesPerSession > 0 && maxNodes > 0 && maxMessagesPerSecond > 0, "A limit is 1 at least.")
    require(maxFileSize > 0 && maxFilesSize > 0, "A limit is 1 at least.")
  }
}

object RemoteSettings {
  def apply(): RemoteSettings = new RemoteSettings
}
