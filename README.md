# Scala EE Remote

Pages of [Scala EE UI](https://github.com/anjunar/scala-ee-ui) that live on the server. The first answer is ordinary HTML,
fast and readable without JavaScript. Then the browser connects over a WebSocket and takes over the markup that is there, and
from then on it shows the page and tells what its user does. A handler runs on the server, next to the database. The
application is one JVM project: it compiles nothing to JavaScript and has no REST interface for its own pages. The browser
gets one ready-made program of 15 KB with gzip, the same for every application.

Scala EE Remote is a member of the [Scala EE family](https://docs.anjunar.com/en/start/family), Jakarta EE's concepts in
Scala 3. The family's entry on GitHub, with a link to every library: [anjunar/scala-ee](https://github.com/anjunar/scala-ee)

**0.11 is a preview**: a later version may still change what an application calls.

[The guide](https://docs.anjunar.com/en/guides/ui/remote) builds an application step by step, a list of tasks over a database. Its
[code](https://github.com/anjunar/scala-ee-docs/tree/master/examples/ui-remote) runs with `sbt dev`.

**It is another design than 0.9.** Its code is the earlier `scala-ee-ui-remote` of Scala EE UI at the commit
[`84badb7`](https://github.com/anjunar/scala-ee-ui/tree/84badb779de367e9b5b4308d99ec068d2c26de33), and has learned what Scala EE UI
says of events, sizes and history since. `scala-ee-remote` 0.9.0 and `scala-ee-ui-remote` 1.2.0 on Maven Central are the design before
it: an application of theirs does not run with this one unchanged, and what this one does not have is listed
[below](#what-it-does-not-have).

## Adding it to a build

```scala
libraryDependencies ++= Seq(
  "com.anjunar" %% "scala-ee-remote"         % "2.1.0",
  "com.anjunar" %% "scala-ee-remote-cdi"     % "2.1.0",        // the contexts of CDI in a page
  "com.anjunar" %% "scala-ee-remote-forms"   % "2.1.0",        // forms over models outlive a restart
  "com.anjunar" %% "scala-ee-remote-testkit" % "2.1.0" % Test, // a page in a test
  "com.anjunar" %% "scala-ee-websocket"      % "2.0.0"          // the server
)
```

The first is enough for pages; it brings Scala EE UI 2.1.0. Scala EE Reflection's plug-in for sbt describes the endpoint, and Scala EE CDI's
includes it. It needs sbt 2.1 and Scala 3.9.0 or later; the family is built and checked on JDK 25. An application must not have
`scala-ee-ui-remote` beside it: both have the same package and the same names of classes.

## A page

Two things make it one. The pages that are open, and the endpoint where a browser is connected to its page:

```scala
val ui = new RemoteUi(visit => new Document(visit.url)(using visit.environment.executionContext))

@ServerEndpoint("/ui")
class UiEndpoint extends RemoteEndpoint(ui)
```

The first answer of each page is the same `Document`, rendered with `UiServer.renderToStringAsync` of Scala EE UI, and its status
is the application's to set. The document names the program that shows the page, which the server sends at that address:

```scala
head.bind(RemoteClient.script(src = s"/${RemoteClient.fileName}", socket = "/ui"))

// for a request of s"/${RemoteClient.fileName}"
response.contentType = "text/javascript; charset=utf-8"
response.setHeader("Cache-Control", "public, max-age=31536000, immutable")
response.writer.write(RemoteClient.source)
```

What to know:

* **Work that waits goes into `later`.** A handler collects what it changes and must not wait meanwhile; Scala EE ORM
  refuses to load there. `RemoteUi.later { database.session(...) }` runs right after it and may.
* **A default is prevented where the handler is declared**, `on("dragover", EventRule.prevent)` and
  `on("keydown", Keys("ArrowDown").prevent)`: when a handler on the server runs, the browser has long acted.
* **A `Property` belongs to one page.** What several pages show together each reads for itself, best from a live query
  (`database.live`), which brings the news to each.
* **Handlers are the server's interface.** Check in them what the user may do. `visit.caller` says who is asking.
* **Give controls a `name` that is unique in the page.** After a restart of the server a page is made again, and what was
  typed is put back by name. What else has to survive, and a reload too, is [below](#what-the-user-has-not-saved).
* **Long lists belong into `tableView`, `virtualList` or `dataGrid`.** The server makes the rows that are seen and a screen
  of them on either side, whether there are fifty or a hundred thousand. With a `RemoteListProperty` it also reads no more
  than these. Its loader is a `Future`: let it read the database on a pool of your own, as a route's loader does, and give
  the list the page's `ExecutionContext`:

  ```scala
  val tasks = new RemoteListProperty[Task, Rows](
    RemoteLoader(rows => Future(database.readOnlySession(read(rows)))(using reading)),
    Rows(from = 0, count = 50),
    executionContext = page,
    sortUpdater = Some((rows, sorting) => rows.copy(sorting = sorting)),
    rangeQueryUpdater = Some((rows, from, count) => rows.copy(from = from, count = count))
  )
  ```

  Give the list a height, of its own or of what is around it; without one it grows with its rows. `crawlable = true` keeps
  position and order over a reload and a restart of the server.
* The browser's own objects are not there: no `dom.window`. What does not work for that reason is listed in
  [the architecture](docs/ARCHITECTURE.md), 16.4. Tables and windows are not on that list: the browser drags their columns and
  edges by itself, and the page hears where they are. The sample has a page for it, *Table*.

## Sessions, signing out and CDI

`@ServerEndpoint(value = "/ui", configurator = classOf[RemoteHandshake])` ties a page to the browser's HTTP session and to the
user who is signed in. A handler signs out with `HttpSession.invalidate()`: every page of the session ends, and its browser
loads the document again. It is the same when the session runs out, when somebody else signs in within it, and for the pages
that `ui.end(...)` names. While the user does something, the session stays alive.

`scala-ee-remote-cdi` adds the contexts of CDI. A component injects as in any page, `inject[T]`; request-scoped beans live as long as
the page, session-scoped ones are those of the browser's session:

```scala
@ApplicationScoped class OpenPages(container: Instance[Any]) extends Pages {
  private val cdi = new RemoteCdi(container)
  val ui          = new RemoteUi(visit => new Office(visit.url), RemoteSettings.default.withScope(cdi))
}

@ServerEndpoint(value = "/ui", configurator = classOf[RemoteCdiHandshake])
class UiEndpoint(pages: Pages) extends RemoteEndpoint(pages.ui)
```

`cdi.first(request)` surrounds the first answer in the same way. A whole application with all of it is in
[sample](sample/src/main/scala/com/anjunar/scalaee/ui/remote/sample): `sbt sample/run`, then http://127.0.0.1:8080, with any name
to sign in.

## Pages for everybody

The server has a page only while somebody uses it. A document that is only read costs it no more than the HTML, if it says that
its page can wait for its user:

```scala
head.bind(RemoteClient.script(s"/${RemoteClient.fileName}", "/ui", ui.waking(isSignedIn = user.isDefined)))
```

A signed-in user's page is made at once, everybody else's with the first movement of the pointer, touch or key, and with many pages
open only when somebody wants something of it. The first click counts: the page gets it as soon as it is there. `Waking` has the
three rules to choose from by hand. Links, and forms with an `action`, work without a page.

A page that nobody uses is *parked*: the browser goes on showing it, the server has it no more, and with the next movement it is made
again, with what the user had entered. That is after 30 minutes without anything done, or 5 without being seen, for who is signed in, and
after 5 and 1 for everybody else.

```scala
RemoteSettings.default.withParking {                                    // for how long, by the caller
  case RemoteCaller(_, Some(_)) => RemoteParking(idleFor = 2.hours, hiddenFor = 30.minutes)
  case caller                   => RemoteParking.byCaller(caller)
}

RemoteUi.keepOpen()                                                     // in a component: not while it is there
```

What a parked page does not remember is what a restart loses: give controls a unique `name`, and see
[what the user has not saved](#what-the-user-has-not-saved). For the style sheet the document's root has `data-ui-remote`: `connecting`,
`connected`, `lost`, `parked`, `busy` if the server had no room for a page that somebody wanted to use, and `over` for one that ended for good:
its texts were too long, or it failed again and again. The sample has a page for
everybody at http://127.0.0.1:8080/welcome.

The server has 10,000 pages at the most, `withMaxPages`. So that nobody takes them all:

```scala
RemoteSettings.default.withMaxPagesEach(20)                             // of a user, or of an address where nobody is signed in
```

The address is what the endpoint's handshake says. `RemoteCdiHandshake` has the request's; behind a proxy the server has to be told to believe it
(`ProxyPeerAddressHandler` in Scala EE HTTP), or all visitors count as one. Without CDI, override `address` of `RemoteHandshake`. The second
argument of `withMaxPagesEach` says otherwise for whom a page counts.

## Files

A file goes by HTTP beside the page's connection. The servlet for it stands below the path that the settings name:

```scala
val ui    = new RemoteUi(page, RemoteSettings.default.withFiles("/files"))
val files = new RemoteFiles(ui)
info.addServlet(Servlets.servlet("files", files).addMapping(files.mapping))
```

A handler gives one to the browser, and a field takes them from the user:

```scala
onClick(_ => RemoteFiles.download("customers.csv", "text/csv; charset=utf-8")(out => customers.writeCsv(out)))

val upload = fileUpload(file => customers.read(file.inputStream)) { accept(".csv", "text/csv"); maxSize(2 * 1024 * 1024) }
text(upload.progress.map(_.fold("")(file => s"${file.name}: ${file.received * 100 / file.size} %"))) {}
```

`upload.problem` says why a file has not come. A file may have 10 MB if `maxSize` says nothing else, and no more than the deployment's
`maxEntitySize` lets through.

## Charts

A chart of lines and bars needs no island. `scala-ee-ui-browser-charts` has it as a component, which follows its data on the server, and the browser is
told what has changed of it:

```scala
own(book.onSale(() => later(sales.setAll(book.all))(using this)))

cartesianChart(sales) {
  caption = "Revenue by month"
  xAxis(_.month) {}
  barSeries("Revenue", _.revenue) {}
}
```

A page has to have the chart's style sheet, `Chart.css`. The tooltips and the layout are in it, so the pointer over a chart and a window that changes its size
send nothing. `onPick` hears of a click. The sample has such a page at `/sales`.

## What runs in the browser

An editor, a map, a drawing that follows the hand is an island: an element that a program in the browser fills. The page gives it properties and hears its
events, and one with a `value` is a field of a form:

```scala
island("sales-map", HeadEntry.module("/maps.js")) {
  give("places", places.map(_.asJson))
  on("picked")(event => region.set(event.detail))
}
islandInput("office-stars", HeadEntry.module("/office-stars.js"))(_.stars) {}
```

What happens in an island wakes no parked page, unless the page listens there. Any custom element will do. One in Scala.js is filled with `IslandElement.define` of Scala EE UI; the sample's
[stars](sample/src/main/resources/office-stars.js) are some lines of JavaScript. The application serves the program, as it does Remote's.

A field may hold long texts: of one that the server knows it gets only what is new. `RemoteSettings.withLongestText` is the limit, 4 million
characters for all long texts of a page. The page of a browser that tells more ends, and `data-ui-remote` at the document's root is `over`.
`withMostText` is the limit for all pages together, 64 million characters: who finds no room keeps the text in the browser, which tells it
again later. A page's first 65,536 characters are not counted, so that forms work whatever others do.

## What the user has not saved

A page that is made again, after a reload or a restart of the server, begins with what the user had entered in its forms and with
every value that it asks for with `remembered`:

```scala
val states = new RemoteForms(EncryptedStates.in(Path.of("data", "remote.key")))     // the first start makes the file
val ui     = new RemoteUi(page, RemoteSettings.default.withStates(states))

val tab = remembered("customer.tab", Tab.Contacts)                                  // a Property like any other
```

The browser keeps it, encrypted, and only for the same user. Passwords, codes and card data are never in it. If somebody else has
saved the record meanwhile, the form shows theirs and offers what was entered. `Form.saved()` tells a form that stays open that it
is saved. `EncryptedStates` alone is enough for `remembered`; `RemoteForms`, in `scala-ee-remote-forms`, adds the forms over models and
takes the application's `JsonMapper`, which entities that refer to others need: one that takes a reference as it is.

Two servers behind one address need the same secret, and it belongs into no repository. Call `ui.close()` before the server stops, as the
sample does: then a restart loses nothing.

## Testing a page

`scala-ee-remote-testkit` uses a page as its user does, without a browser and without waiting times:

```scala
val browser = new TestBrowser(server.address)        // the application on a free port, with its sign-in
browser.post("/sign-in", "user" -> "ada")
val page = browser.open("/new")
page.field("Name").enter("Joan")
page.button("Save").click()
page.await(page.title == "Customers")
```

A second window is `browser.open` again, another user another `TestBrowser`. `page.lose()` and `comeBack()` break the connection,
`remake()` is a restart of the server, `reload()` a reload, `leaveAlone()` a user who goes away until `wake()`. `field.attach(TestFile("new.csv", "text/csv", "..."))` chooses a file, and `page.takeFiles()`
has those that the page gave. An island is a field, and `element.fire("picked", "May")` one of its events. `TestPage(ui, "/new")` does without a server. The sample's
[tests](sample/src/test/scala/com/anjunar/scalaee/ui/remote/sample/OfficeSpec.scala) show it all.

The design, with the reasons for it and what it costs, is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## What it does not have

0.9.0 has these, and this one does not:

* `scala-ee-remote-ember`, a document editor as a field of a form. Scala EE UI Ember has its editors as islands from 3.8 on, and those run in a
  page of this Remote: [the one for web pages](https://github.com/anjunar/scala-ee-ui-ember/blob/v3.8.0/docs/ISLAND.md) and
  [the small one for Markdown](https://github.com/anjunar/scala-ee-ui-ember/blob/v3.8.0/docs/MARKDOWN-ISLAND.md).
* `remoteView`, a page on the server within a page of the browser's own.
* The plug-in for sbt with `remoteCheck`, which finds calls into the browser in the code of a page.
* A limit for the nodes of one page and for the messages of a browser in a second, and the warning when a handler takes long.
* `template/`, an application to begin with. [`sample`](sample) is one with a sign-in, but part of this build.
* What a GraalVM native image needs to know. Nobody has tried one, nor a real phone.

## Building from source

JDK 25 and sbt 2.1. The browser tests need Node.js and Playwright.

```
sbt "remote/testFull; remoteJS/testFull"      the page's end, on the JVM and on Node.js
sbt "remoteForms/testFull"                    what comes back in a form
sbt "remoteTestkit/testFull; sample/testFull" the test kit, and with it an application on a server
sbt "browserTests/fastLinkJS; sample/sampleClasspath"
                                              then in npm/browser-tests: npm install, npx playwright test
```

## Licence

[MIT](LICENSE)
