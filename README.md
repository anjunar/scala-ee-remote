# Scala EE Remote

Pages of [Scala EE UI](https://github.com/anjunar/scala-ee-ui) that run on the server. A page is a component with its state
and its handlers, as in the browser, only that it is mounted where the data is: a click calls a method that can ask the
database, and the browser gets what changed on the screen. The application has no client, no REST interface for its own
pages, and no Scala.js in its build.

It is meant for the parts of an application that people work in: administration, forms, lists of customers. A page that
many strangers read is better rendered or run in the browser, since every open page costs memory on the server.

Scala EE Remote is a member of the [Scala EE family](https://docs.anjunar.com/en/start/family), Jakarta EE's concepts in
Scala 3. The family's entry on GitHub, with a link to every library: [anjunar/scala-ee](https://github.com/anjunar/scala-ee)

**It is not released yet.** What works and what does not is in [What there is](#what-there-is).

## Adding it to a build

```scala
libraryDependencies += "com.anjunar" %% "scala-ee-remote" % "0.9.0-SNAPSHOT"
```

It brings Scala EE UI, Scala EE Servlet and Scala EE WebSocket. The browser's part is in its JAR, 19 KiB with gzip. It needs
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
- **It ends.** With the window, with the login, and when its browser does not come back within a minute.
- **It belongs to one browser.** Nobody else reaches it. By default it opens only for somebody who is signed in, with what
  authenticates the deployment's requests.

What a page has to do itself: check, at each action, that the user may do it, since a page stays open for long. And say
beforehand what the browser is to do with an event, `on("submit", EventRule.prevent) { … }`: when a handler on the server
hears of it, it is too late for `preventDefault()`.

## Settings

```scala
RemoteSettings()
  .setName("office").setPath("/office")            // several applications in one deployment
  .setUser(request => signedIn(request))           // else the request's remoteUser
  .addStyles("/files/office.css")
  .setGrace(2.minutes)                             // how long a page waits for its browser
  .setMaxPagesPerSession(10)
  .setLatency(300.millis)                          // for development: as on a slow connection
```

An application with WebSocket endpoints of its own gives them to `setWebSockets` and installs them after Remote.

## A remote page in a page of the browser's

An application with a client of its own shows a remote page as a component. The module is for Scala.js:

```scala
libraryDependencies += "com.anjunar" %% "scala-ee-remote-player" % "0.9.0-SNAPSHOT"

remoteView("/_remote/office/start", "/office/customers")
```

## What there is

| | |
|---|---|
| Pages, events, fields, going on after an interruption, limits, the player | works in Chromium, Firefox and WebKit |
| Tables, forms and most controls of Scala EE UI | work; the keyboard within a table and its editors do not yet |
| Addresses and navigation within a page, services from CDI, files | next |
| A page that survives a restart of the server | planned; today the user loads it again |
| Measuring, focus and dialogs from the server, parts that run in the browser | planned |

The design, with the reasons for it, is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Building from source

JDK 25 and sbt 2.1. The browser checks need Node.js and Playwright.

```
sbt remoteTests/test                                               the server's end
sbt "playerCheck; reflectionCheck"                                 the player's size, reflection at run time
sbt "remoteTests/testServerClasspath; playerTests/fastLinkJS"      then in npm/browser-tests: npx playwright test
sbt publishAllLocal                                                then in npm/browser-tests: node template.mjs
```

It builds on Scala EE UI 1.3, which is not released either: its `publishLocal` comes before.

## Licence

[MIT](LICENSE)
