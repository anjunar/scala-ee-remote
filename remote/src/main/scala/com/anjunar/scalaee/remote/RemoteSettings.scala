package com.anjunar.scalaee.remote

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.json.mapper.spi.AccessControl
import com.anjunar.scalaee.json.mapper.time.javaTime
import com.anjunar.scalaee.remote.internal.PageStates
import com.anjunar.scalaee.servlet.http.HttpServletRequest
import com.anjunar.scalaee.ui.component.UiErrorHandler
import com.anjunar.scalaee.ui.i18n.I18nRuntime
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo

import java.nio.charset.StandardCharsets.UTF_8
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

  /** Whether the document has the page in it, as HTML with the status that the page says: for whoever reads it without a
    * script, a search engine for one, and for everybody else until the page itself is there. For that the page is built
    * once more, before its browser gets anything, and is over again at once; what it does while it is built it does twice
    * then. Without it a browser gets an empty document and fills it when the page is there.
    */
  var htmlFirst: Boolean = true

  /** How long a document waits for what its page loads. After that it goes out as it is, with the status 503. */
  var documentWithin: FiniteDuration = 5.seconds

  /** When the page comes alive whose document a browser shows (`htmlFirst`). `Waking.byVisitor` is what holds if nobody says
    * otherwise: at once for who is signed in, and for everybody else with the first sign that somebody is there. A page
    * that is mostly read, a manual for one, can wait until somebody touches what it listens to:
    * `setWaking(page => if (page.address.startsWith("/docs")) Waking.OnTouch else Waking.byVisitor(page))`. A page that calls
    * `Remote.keepOpen` while it is built comes alive at once. When `maxPages` comes near, those who are not signed in wait
    * for a touch, whatever this says.
    */
  var waking: PageRequest => Waking = Waking.byVisitor

  /** How long a cache may keep a document that has nothing of anybody's: nobody is signed in, there is no HTTP session, and
    * the page does not come alive at once. With 0, which holds if nobody says otherwise, a browser asks before it shows one
    * again.
    */
  var cacheFor: FiniteDuration = Duration.Zero

  /** What the browser may load and run in the document, its `Content-Security-Policy`. If nobody says otherwise: scripts,
    * style sheets, fonts and connections of this server, pictures of this server and those that are written in the page,
    * nothing that is written into the document itself, and no frame of another site around it. An application that needs
    * more says all of it; an empty text sends no policy. What the page sets as styles of single elements is a style sheet in
    * the document, whose digest is added to either.
    */
  var contentSecurityPolicy: Option[String] = None

  /** The document's title, for a page that sets none. */
  var title: String = ""

  /** The addresses of the application's style sheets, for the document. */
  var styles: Seq[String] = Seq.empty

  /** Who is signed in: whoever the authentication in front of the application says. */
  var user: HttpServletRequest => Option[String] = _.remoteUser

  /** Whether a page opens for somebody who is not signed in. It costs memory for everybody who uses one (`waking`). */
  var anonymous: Boolean = false

  /** How long a page waits for its browser to come back. */
  var grace: FiniteDuration = 60.seconds

  /** How long a page goes on that its browser has hidden, in a tab behind another for one. After that the server keeps
    * nothing of it, and the page is built again when the user is back: at the same address, with what was entered.
    */
  var hiddenFor: FiniteDuration = 5.minutes

  /** The same for a page whose user does nothing. `Remote.keepOpen` is for one that has to go on. */
  var idleFor: FiniteDuration = 30.minutes

  /** How long a page goes on at the most that is hidden and whose user is not signed in: they are many, and most do not come
    * back. `hiddenFor` holds for it as well.
    */
  var hiddenForAnonymous: FiniteDuration = 1.minute

  /** The same for one whose user does nothing. */
  var idleForAnonymous: FiniteDuration = 5.minutes

  /** What the browser keeps of a page is encrypted with this secret, so that the page can be built again after a restart of
    * the server; the others are the ones before it. Without one the server makes up its own with each start, and what was
    * entered then is lost with it.
    */
  var secrets: Seq[Array[Byte]] = Seq.empty

  /** How long the browser can come back with it. */
  var stateLifetime: FiniteDuration = 1.day

  /** The most characters that a page's state may have, as it goes over the wire. */
  var maxStateSize: Int = 256 * 1024

  /** Writes what the user has entered in a form over a model and not saved. It has to know the model's identities, and must
    * not validate: what is entered is not complete yet. One for the entities of Scala EE ORM is
    * `OrmJson.configureClient(JsonMapper.builder.access(AccessControl.permitAll).javaTime())` with a resolver that takes a
    * reference as it is (README, "A page that comes back").
    */
  var formMapper: JsonMapper = JsonMapper.builder.access(AccessControl.permitAll).javaTime().build()

  /** The pages one browser may have open. When it opens another one, a hidden one ends that can be built again. */
  var maxPagesPerSession: Int = 20

  /** The pages this application may have open. While there are as many, no other comes alive, and who has a document reads
    * on in it.
    */
  var maxPages: Int = 10000

  /** The nodes a page may have. One that shows more ends. */
  var maxNodes: Int = 50000

  /** What a browser may say in a second, on the average. One that says more is heard later. */
  var maxMessagesPerSecond: Int = 200

  /** The characters that a browser may say at once, and that a user may enter in the fields of a page, its long texts
    * altogether: 4 Mi, and not less than the state of a page. What is longer ends the page. A document with its pictures in it is long; they belong into a
    * store of the application's.
    */
  var maxMessageSize: Int = 4 * 1024 * 1024

  /** What fills the islands of the pages in the browser. */
  var islands: Seq[IslandCode] = Seq.empty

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
  def setHtmlFirst(htmlFirst: Boolean): RemoteSettings                     = { this.htmlFirst = htmlFirst; this }
  def setDocumentWithin(within: FiniteDuration): RemoteSettings            = { documentWithin = within; this }
  def setWaking(waking: PageRequest => Waking): RemoteSettings             = { this.waking = waking; this }
  def setCacheFor(cacheFor: FiniteDuration): RemoteSettings                = { this.cacheFor = cacheFor; this }
  def setContentSecurityPolicy(policy: String): RemoteSettings             = { contentSecurityPolicy = Some(policy); this }
  def setTitle(title: String): RemoteSettings                              = { this.title = title; this }
  def addStyles(addresses: String*): RemoteSettings                        = { styles = styles ++ addresses; this }
  def setUser(user: HttpServletRequest => Option[String]): RemoteSettings  = { this.user = user; this }
  def setAnonymous(anonymous: Boolean): RemoteSettings                     = { this.anonymous = anonymous; this }
  def setGrace(grace: FiniteDuration): RemoteSettings                      = { this.grace = grace; this }
  def setHiddenFor(hiddenFor: FiniteDuration): RemoteSettings              = { this.hiddenFor = hiddenFor; this }
  def setIdleFor(idleFor: FiniteDuration): RemoteSettings                  = { this.idleFor = idleFor; this }
  def setHiddenForAnonymous(hiddenFor: FiniteDuration): RemoteSettings     = { hiddenForAnonymous = hiddenFor; this }
  def setIdleForAnonymous(idleFor: FiniteDuration): RemoteSettings         = { idleForAnonymous = idleFor; this }
  def setStateLifetime(lifetime: FiniteDuration): RemoteSettings           = { stateLifetime = lifetime; this }
  def setMaxStateSize(characters: Int): RemoteSettings                     = { maxStateSize = characters; this }
  def setFormMapper(mapper: JsonMapper): RemoteSettings                    = { formMapper = mapper; this }

  /** The secret, and those before it: 32 characters at least, the same ones for all servers of the application. */
  def setSecret(secret: String, before: String*): RemoteSettings = { secrets = (secret +: before).map(_.getBytes(UTF_8)); this }

  /** The secret is in this file. The first start makes it. */
  def setSecretFile(file: Path): RemoteSettings = { secrets = Seq(PageStates.secretIn(file)); this }

  def setMaxPagesPerSession(pages: Int): RemoteSettings                    = { maxPagesPerSession = pages; this }
  def setMaxPages(pages: Int): RemoteSettings                              = { maxPages = pages; this }
  def setMaxNodes(nodes: Int): RemoteSettings                              = { maxNodes = nodes; this }
  def setMaxMessagesPerSecond(messages: Int): RemoteSettings               = { maxMessagesPerSecond = messages; this }
  def setMaxMessageSize(characters: Int): RemoteSettings                   = { maxMessageSize = characters; this }
  def addIslands(codes: IslandCode*): RemoteSettings                       = { islands = islands ++ codes.filterNot(islands.contains); this }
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

  private[remote] def policy: String = contentSecurityPolicy.getOrElse {
    val styles = if (islands.exists(_.hasInlineStyles)) "'self' 'unsafe-inline'" else "'self'"
    s"default-src 'self'; img-src 'self' data: blob:; style-src $styles; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'self'"
  }

  private[remote] def check(): Unit = {
    require(contentSecurityPolicy.forall(_.forall(char => char >= ' ' && char <= '~')), "A content security policy is one line of plain characters.")
    require(name.matches("[A-Za-z0-9_-]+"), s"The name of a remote application is letters, digits, - and _, not '$name'.")
    require(path.startsWith("/") && (path == "/" || !path.endsWith("/")), s"The path of a remote application begins with / and does not end with one, unlike '$path'.")
    require(texts.nonEmpty, "The player needs its texts in one language at least.")
    require(grace > Duration.Zero && busyWarning > Duration.Zero && latency >= Duration.Zero, "A time cannot be negative.")
    require(documentWithin > Duration.Zero, "A document has to be given some time.")
    require(maxPages > 0 && maxPagesPerSession > 0 && maxNodes > 0 && maxMessagesPerSecond > 0, "A limit is 1 at least.")
    require(maxFileSize > 0 && maxFilesSize > 0, "A limit is 1 at least.")
    require(cacheFor >= Duration.Zero && hiddenForAnonymous > Duration.Zero && idleForAnonymous > Duration.Zero, "A time cannot be negative.")
    require(hiddenFor > Duration.Zero && idleFor > Duration.Zero && stateLifetime > Duration.Zero, "A time cannot be negative.")
    require(maxStateSize > 0 && maxStateSize <= 1024 * 1024, "The state of a page has 1 MiB at most; a browser keeps no more.")
    // The browser says more than the state in its first message.
    require(maxMessageSize >= maxStateSize + 64 * 1024, "A browser has to be allowed to say the state of a page: RemoteSettings.setMaxMessageSize.")
    require(secrets.forall(_.length >= PageStates.SecretLength), s"A secret has ${PageStates.SecretLength} characters at least.")
    require(formMapper.validator.isEmpty, "The mapper of the forms must not validate: what is entered in a form is not complete yet.")
  }
}

object RemoteSettings {
  def apply(): RemoteSettings = new RemoteSettings
}
