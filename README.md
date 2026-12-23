# Scala EE Remote

Pages of [Scala EE UI](https://github.com/anjunar/scala-ee-ui) that run on the server. A page is a component with its state
and its handlers, as in the browser, only that it is mounted where the data is: a click calls a method that can ask the
database, and the browser gets what changed on the screen. The application has no client, no REST interface for its own
pages, and no Scala.js in its build.

It is meant for the parts of an application that people work in: administration, forms, lists of customers. A page that
many strangers read is better rendered or run in the browser, since every open page costs memory on the server.

Scala EE Remote is a member of the [Scala EE family](https://docs.anjunar.com/en/start/family), Jakarta EE's concepts in
Scala 3. The family's entry on GitHub, with a link to every library: [anjunar/scala-ee](https://github.com/anjunar/scala-ee)

**0.9 is a preview**: a later version may still change what an application calls. What works and what does not is in
[What there is](#what-there-is).

## Adding it to a build

```scala
libraryDependencies += "com.anjunar" %% "scala-ee-remote" % "0.9.0-SNAPSHOT"
```

It brings Scala EE UI, Scala EE Servlet and Scala EE WebSocket. The browser's part is in its JAR, 33 KiB with gzip. It needs
sbt 2.1 and Scala 3.9.0 or later; the family is built and checked on JDK 25.

## A first example

```scala
final class Counter extends ElementComponent:
  val tagName = "main"

  private val count = Property(0)                  // stays on the server

  override def compose(): Unit =
    render(this) {
      paragraph { text(count.map(_.toString)) {} }
      button("One more") {
        on("click") { _ => count.set(count.get + 1) }
      }
    }

val info = Servlets.deployment
Remote.install(info, RemoteSettings().setTitle("Counter").setAnonymous(true))(_ => new Counter)

val container = Servlets.newContainer().addDeployment(info)
container.deploy()
HttpServer.builder.addHttpListener(8080, "127.0.0.1").setHandler(container.start()).build().start()
```

[`template/`](template) is this as an application of its own: `sbt run`, and open http://localhost:8080/.

## What a page can rely on

- **It is alone.** Its handlers run one after the other, on a thread of its own that may wait. A handler that takes long holds
  up no other page.
- **An interruption loses nothing.** The browser connects again by itself. What the user typed meanwhile is there, on both
  ends, and the cursor is where it was. An order goes out once.
- **It may ask the database.** What waits or loads goes into `Remote.later { … }`, which runs right after the handler: a handler
  is a batch of changes, and the browser shows them before the work begins.
- **It ends.** With the window, with the login, when its browser does not come back within a minute, and when nobody uses it for
  long. Then it is [built again](#a-page-that-comes-back) as soon as the user is back.
- **It belongs to one browser.** Nobody else reaches it. By default it opens only for somebody who is signed in, with what
  authenticates the deployment's requests.

What a page has to do itself: check, at each action, that the user may do it, since a page stays open for long. And say
beforehand what the browser is to do with an event, `on("submit", EventRule.prevent) { … }`: when a handler on the server
hears of it, it is too late for `preventDefault()`.

## Addresses, services and files

A page's own router works as in the browser: links, Back and Forward, the title, how far the list was scrolled.

```scala
Router.navigate("/customers/42")
Router.back("/customers")            // after saving: to the list as it was searched and scrolled
```

With `scala-ee-remote-cdi` a page injects the application's services. They run where the page runs, so each has to ask
itself whether the user may do what it does:

```scala
libraryDependencies += "com.anjunar" %% "scala-ee-remote-cdi" % "0.9.0-SNAPSHOT"

Remote.install(info, RemoteSettings().setScopes(RemoteCdi(container)))(page => new Customers)

on("submit", EventRule.prevent) { _ => Remote.later { inject[CustomerService].save(customer) } }
```

Request-scoped beans live as long as the page, which can be hours. A service begins its transaction in the call.

Files go over HTTP beside the page:

```scala
RemoteFiles.current.download("customers.csv", "text/csv", bytes)

fileUpload(file => customers.read(file.inputStream)) { accept(".csv", "text/csv"); maxSize(2 * 1024 * 1024) }
```

A user who works in a page stays signed in, and one who does nothing is signed out as elsewhere. Signing out ends all pages.

## A document in a form

`scala-ee-remote-ember` has the editor [Ember](https://github.com/anjunar/scala-ee-ui-ember) as a field. The editor runs in the browser, and the page has
the document:

```scala
libraryDependencies += "com.anjunar" %% "scala-ee-remote-ember" % "0.9.0-SNAPSHOT"

RemoteSettings().addIslands(EmberInput.code)

form("offer", offer) {
  emberInput(_.text) {
    label("The offer's text")
    pictures("/service/pictures")      // takes a POST with a picture and answers with its address
  }
}
```

`offer.text` is a `Property[String]` with Ember's JSON. It comes from the browser, so read it with
`scala-ee-ui-ember-document-formats` before it is stored; that also makes HTML of it.

What else has to run in the browser, a map or a chart, is an `island` of Scala EE UI, whose program the application gives out with an `IslandCode`
([architecture](docs/ARCHITECTURE.md), 7.6).

## A page that comes back

A page is built again when the server was started again, also with a new release, when the user loads it again, and when its
tab was hidden for more than five minutes. What the user had entered in a form and not saved is there again, with the cursor where
it was. A form over a model does that by itself:

```scala
form(customer) {
  input(_.name) {}
  arrayForm(_.contacts) { input(_.phone) {} }
  on("submit", EventRule.prevent) { _ => Remote.later { service.save(customer); Form.saved() } }   // for a form that stays open
}
```

Everything else that should come back gets a name:

```scala
val tab    = remembered("customer.tab", Tab.Contacts)     // a Property like any other
val search = remembered("customers.search", "")
```

If somebody else has saved the record in the meantime, the form shows theirs and offers what was entered: nothing is
overwritten. After saving, nothing comes back. Passwords, codes and card data never leave the page; a field of another kind
that should not either says `Control.secret()`. The form's notice is `div.ui-form-notice`, for the application to style, and
`FormNotice.translations` has its texts in German.

**The application needs a secret for it.** The browser keeps the entries, encrypted, and nobody but this server reads them:

```scala
RemoteSettings().setSecretFile(Path.of("data", "remote.key"))    // the first start makes the file; keep it out of the repository
```

Two servers behind one address need the same secret, and a proxy that keeps a browser with one of them, as its session does anyway. Without a secret
everything works but the restart.

**Entities of Scala EE ORM need a mapper** that takes references as they are:

```scala
object References extends EntityResolver:
  private val root = Reflection.of[Root]
  def resolve(requests: Seq[ReferenceRequest]): Seq[Resolution] = requests.map { request =>
    if request.held.nonEmpty then Resolution.Existing(request.held.get)
    else if request.actual.isSubclassOf(root) then Resolution.Existing(Ref[Root](request.id.asInstanceOf[UUID]))
    else Resolution.New                                          // a row that the user has added
  }

RemoteSettings().setFormMapper(
  OrmJson.configureClient(JsonMapper.builder.access(AccessControl.permitAll).javaTime()).resolver(References).build()
)
```

A reference that the user had changed comes back with its id and is not loaded: a page that shows more of it than the id asks for it.

A page that has to go on without its user, a display on a wall for one, says so: `Remote.keepOpen()` in a component keeps the
page running for as long as the component is there.

## Testing a page

`scala-ee-remote-testkit` uses a page as its user does, without a browser and in milliseconds:

```scala
libraryDependencies += "com.anjunar" %% "scala-ee-remote-testkit" % "0.9.0-SNAPSHOT" % Test

val page = RemoteTestKit.open(new Counter)
page.button("One more").click()
assert(page.text.contains("1"))
page.resume()                                       // the server was started again
```

`RemoteTestKit.deploy(info)` starts a whole deployment, with its sign-in and its services:

```scala
val browser = site.browser()
browser.post("/login", "user=ada&password=…")
val page = browser.open("/customers/42")
page.field("Name").enter("Ada Lovelace")
page.button("Save").click()
page.await(page.address == "/customers")
```

It has no layout and no style sheets. How a page looks, and what an editor in it does, is for a few tests in browsers.

## What compiles and does not run

Scala EE UI knows the browser, so `dom.window.alert` compiles for the server too. And a `var` in an `object`, harmless in a browser, belongs to all users
at once on a server. The plug-in finds both, before `test`, `package` and `run`:

```scala
addSbtPlugin("com.anjunar" % "sbt-scala-ee-remote" % "0.9.0-SNAPSHOT")          // project/plugins.sbt

lazy val server = project.enablePlugins(ScalaEeRemotePlugin)

remoteCheckAllowed += RemoteAllowed("shop.Rates", "cache", because = "the same for everybody, and safe for threads")
```

With `sbt-scala-ee-dev`, `sbt dev` shows a change in the browser some seconds after it was saved, with the form as it was filled in. The template has both.

## Security

- **The document has a strict content security policy** by itself: scripts, styles and connections from this server only, no frame of another site's.
  `setContentSecurityPolicy` changes it, for a font from elsewhere for one. Ember needs styles in the document, so an application that gives it out allows
  those.
- **Each action checks the user's rights.** A page stays open for long, and keeps what it was opened with.
- **A logout ends the pages** when it ends the session, and so does another user who signs in within it. One that keeps the session calls
  `RemotePages.end(session)`.
- **`setAnonymous(true)` is for pages that anybody may open**: each costs memory, and `setMaxPages` is what holds them.

## Settings

```scala
RemoteSettings()
  .setName("office").setPath("/office")            // several applications in one deployment
  .setUser(request => signedIn(request))           // else the request's remoteUser
  .addStyles("/files/office.css")
  .setGrace(2.minutes)                             // how long a page waits for its browser
  .setHiddenFor(10.minutes).setIdleFor(1.hour)     // how long a page runs that nobody uses
  .setMaxPagesPerSession(10)
  .setMaxMessageSize(8 * 1024 * 1024)              // the longest text that somebody enters
  .setLatency(300.millis)                          // for development: as on a slow connection
```

An application with WebSocket endpoints of its own gives them to `setWebSockets` and installs them after Remote.

## A remote page in a page of the browser's

An application with a client of its own shows a remote page as a component. The module is for Scala.js:

```scala
libraryDependencies += "com.anjunar" %% "scala-ee-remote-player" % "0.9.0-SNAPSHOT"

remoteView("/_remote/office/start", "/office/customers")
```

Without the second argument the page follows the application's router, so that a part of its addresses is the server's:

```scala
Route.lasting("/office/*")(_ => Future.successful(Route.component(remoteView("/_remote/office/start"))))
```

An application that is only shown this way needs no documents of its own: `setDocuments(false)`.

## What there is

| | |
|---|---|
| Pages, events, fields, going on after an interruption, limits, the player | works in Chromium, Firefox and WebKit |
| Tables, forms and nearly all controls of Scala EE UI | work: tables scroll and load, over 100,000 rows of a database and more ([measured](docs/evidence/E-R9-many-rows.md)), columns are dragged, cells are edited, with the keyboard too. `imageCropper` does not |
| Addresses and navigation, also within an application of the browser's; services from CDI; files there and back | works in the same browsers |
| Windows and notifications of Scala EE UI | work, windows are moved and made larger |
| A page that is built again after a restart, a release, a reload or a longer absence | works in the same browsers |
| How large an element is, whether it is seen, the focus and scrolling, asked and told by the page | works in the same browsers |
| Parts that run in the browser, and Ember's document editor as one of them | work in the same browsers |
| Tests without a browser, `remoteCheck`, `sbt dev` | work |
| A server as a GraalVM native image | works, the editor too, tried on Windows: it listens after 0.1 s and takes half of the memory; its pauses are longer |
| Phones | work as Playwright has them, a Pixel in Chromium and an iPhone in WebKit; nobody has tried one in the hand |

The design, with the reasons for it, is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Building from source

JDK 25 and sbt 2.1. The browser checks need Node.js and Playwright.

```
sbt remoteTests/testFull                                           the server's end
sbt "playerCheck; reflectionCheck"                                 the player's size, reflection at run time
sbt "remoteTests/testServerClasspath; playerTests/fastLinkJS"      then in npm/browser-tests: npx playwright test
sbt publishAllLocal                                                then in npm/browser-tests: node template.mjs, node dev.mjs
sbt remoteTests/testServerClasspath                                then load/run.ps1 work 1000 30, or in npm/browser-tests: node native.mjs
```

## Licence

[MIT](LICENSE)
