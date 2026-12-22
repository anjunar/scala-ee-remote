# Scala EE Remote: architecture

Draft 0.2, 2026-12-22. A member of the Scala EE family: pages of Scala EE UI that run on the server, for a browser that
shows them over a WebSocket. Decided by the owner on 2026-12-22. Ids: decisions `ADR-Rn`, budgets `B-Rn` (the plan's),
evidence `E-Rn`.

**Status.** The plan's packages R3 and R4 are built and checked. R3 (`docs/evidence/E-R3-runtime-and-player.md`): the
document, the player in the server's JAR, the endpoint, tickets, going on after an interruption, limits, goodbyes, and the
player as a component. R4 (`docs/evidence/E-R4-navigation-services-files.md`): addresses and the way back, a session that
lives as long as its user works, services from CDI, files. Not there yet: a page that survives a restart of the server (R5), measuring and commands to the browser (R6), parts that run in the browser (R7), the load test and the security review
(R8). Nothing is released.

## 1. Purpose and scope

An application that shows and edits its own data mostly has two halves: a client with its models, its calls and its
states of loading, and a server with the same models and the rules. For a back office much of that is work without a
use. Here a page is a component whose handlers run where the data is. The application needs no client, no REST interface for
its own pages, and no Scala.js in its build.

**What it is not for**: a page that many strangers read (every open page costs memory on the server), one that has to work
without a connection, and one that draws or drags at the speed of the hand. Those are pages in the browser, and
`RemoteView` (6.5) shows a remote page within one of them.

| Belongs to | What |
|---|---|
| Scala EE UI, `scala-ee-ui-remote` | The page itself: recording a turn as a batch, the mirror of what the browser shows, the player's core that applies batches and reports events and fields (its ARCHITECTURE 16) |
| Scala EE WebSocket | The connection's protocol, the check of the origin |
| Here | Which page a browser gets, for how long, under which limits; the document; the browser's end of the connection |

## 2. The parts

```
browser window                                   server
┌──────────────────────────────┐                 ┌──────────────────────────────────────────┐
│ document ── player.js        │   GET /…        │ DocumentServlet                          │
│   RemoteClient (6)           │◄────────────────┤   the document, with a ticket            │
│     LivePageView (UI 16.2)   │   WebSocket     │ RemoteFilter ── RemoteSocket, RemoteLine │
│     Notice                   │◄───────────────►│   RemotePage ── LivePage (UI 16.2)       │
└──────────────────────────────┘                 │     the application's component          │
                                                 └──────────────────────────────────────────┘
```

A `RemotePage` is one page in one browser window. A `RemoteLine` is one connection. A page outlives its connection for a
while, and a connection has at most one page.

## 3. The build

| Module | Platform | Published | What |
|---|---|---|---|
| `remote` | JVM | `scala-ee-remote` | 4, 5 and 7. Its JAR has the linked player |
| `remote-cdi` | JVM | `scala-ee-remote-cdi` | 7.4, for a deployment with `scala-ee-servlet-cdi` |
| `player` | Scala.js | `scala-ee-remote-player` | 6, for an application with a client of its own |
| `player-app` | Scala.js | no | The program that `remote`'s JAR has |
| `player-tests`, `remote-tests` | | no | The checks |

`shared` holds what both ends say about the connection (5.2) and is a source directory of both. `template` is an
application of its own.

The player is linked when `remote`'s resources are made, as a classic script. The Closure compiler makes it 22 KiB with gzip;
Scala.js has deprecated that compiler, and without it the player had 36 KiB when it had 19 with it. Both are within B-R1, 60 KiB (`playerCheck`).
A few things keep it small, and undoing one of them is easy to overlook: no `Map` and no `Vector` in what the player
reaches, no interpolated number that brings the formatter, no `split`, which brings a regular expression's whole engine
(7 KiB), and texts read from the start as a plain JavaScript object.

`META-INF/native-image` names the two resources for a GraalVM native image.

## 4. The application's side

### 4.1 Settings

`Remote.install(info, settings)(content)` adds an application's pages to a servlet deployment and returns `RemotePages`. A
deployment can have several applications, told apart by `setName` and `setPath`. `RemoteSettings` follows the family's
descriptions: built before, not changed afterwards.

| Setting | Default | |
|---|---|---|
| `name`, `path` | `app`, `/` | The addresses under `/_remote`, and where the pages are |
| `documents` | yes | Whether the application has documents of its own (6.5) |
| `user`, `anonymous` | `remoteUser`, no | Who somebody is, and whether a page opens for nobody in particular (7) |
| `grace` | 60 s | How long a page waits for its browser |
| `maxPagesPerSession`, `maxPages`, `maxNodes` | 20, 10 000, 50 000 | 7.3 |
| `maxMessagesPerSecond` | 200 | On the average, twice as many at once. More is read later, not refused |
| `busyWarning` | 10 s | 5.3 |
| `document`, `title`, `styles` | | 4.3 |
| `scopes` | none | What the pages run in besides, CDI for one (7.4) |
| `maxFileSize`, `maxFilesSize`, `directory` | 10 MiB, 100 MiB, the system's | 7.5 |
| `i18n`, `texts` | | The page's texts by language, and the player's own (6.4) |
| `errors` | the log | What takes a failure in a page |
| `latency` | 0 | For development: everything takes this long there and back |
| `webSockets` | none | The deployment's own endpoints: a deployment has one list of them |

What cannot be is refused by `install`, with what to do instead: a name twice, endpoints that are installed before.

### 4.2 What a page is opened for

`content` gets a `PageRequest`: the address, language, time zone and window size, which the browser says of itself, and the
user and the HTTP session, which the server knows. It runs in the page's first turn, on the page's thread; what it throws
ends the page with `broken`.

**The address may be any of this server's.** A page within an application of the browser's (6.5) has that one's address, and
says nothing about a right: whether somebody may see what is there is for the component to ask, as it would for an address
within `path`.

`PageRequest.http` is the page as a servlet request, for everything that asks one who is there, in which language and on which
host: the address and the query are the page's, the rest is what the browser sent when it connected. The container's own
object is over by then, so this one is made of what was read in time. It has no body, begins no session and signs nobody in
or out, and says so when it is asked to.

### 4.3 The document

Every address of the application answers `GET` with the same document: the player, the style sheets, an empty element with
the start of a page as JSON, and a line for browsers without scripts. An address asked for as something else than a document
(`Sec-Fetch-Dest: image`, for one) is 404, so that a missing picture opens no page.

There is no script and no style in the text, so that `script-src 'self'; style-src 'self'; connect-src 'self'` holds. It is
`private, no-cache`: the browser may keep it for the way back, and asks before it shows it again. `setDocument` writes
another one around `head` and `body`.

A page at `/` answers every address that nobody else serves, files of the deployment included. An application gives its
files a prefix of their own, as the template does.

### 4.4 Under `/_remote`

| Address | |
|---|---|
| `/_remote/player-<hash>.js`, `.css` | For a year. The name of another version gets the current one with `no-cache`: a document from before an update finds a player |
| `/_remote/<name>/start` | The start of a page as JSON, `no-store` (5.2) |
| `/_remote/<name>/alive` | 204, for the session (7.2) |
| `/_remote/<name>/file/<page>/<file>`, `/upload/<page>/<field>` | 7.5 |
| `/_remote/<name>/socket` | The WebSocket; 426 for anything else |

One filter serves the deployment. For the handshake it finds out who calls, puts that on the thread, and lets the request
pass to Scala EE WebSocket's filter, whose configurator picks it up. So the application's authentication, which is in front,
sees the handshake as it sees every request.

## 5. The server's side

### 5.1 The connection

`RemoteSocket` is the endpoint, `RemoteLine` what it does. Messages of up to 512 KiB are read; a longer one ends the
connection with 1009, and the page waits. A connection that says no `hello` within 10 seconds is closed, and so is one that
says nothing for 150 seconds: the player says something every 25, and a browser in the background lets it once a minute.

**It never waits for the page.** What it reads it hands to the page's thread, so that a ping is answered while a handler
takes long. What waits there is limited to 1 MiB; beyond that it does not read, and TCP holds the browser back.

### 5.2 What the two ends say

Two kinds of messages. One that begins with `[` is the page's and is Scala EE UI's business (its ARCHITECTURE 16.2). The
others are words about the connection: the word, and a line `name: value` for each value.

| Word | From | Values |
|---|---|---|
| `hello` | browser, first | `version`, `ticket`, `address`, `language`, `zone`, `window`; coming back, `page` and `applied` |
| `welcome` | server | `page`, the page's name |
| `ping`, `pong` | browser, server | |
| `failed` | server | A handler has failed; the page goes on |
| `bye` | browser | The window is closed or goes elsewhere |
| `goodbye` | server, last | `reason` |

| Reason | When | What the player does |
|---|---|---|
| `ticket` | It is too old, or from before a restart | Gets another start and tries again |
| `stop` | The server stops | Tries again until it is back |
| `gone` | The server has the page no longer | Says so, with a button to load it again |
| `version` | The player is another version's | The same |
| `elsewhere` | Another connection has the page | The same |
| `limit` | 7.3 | Says so |
| `login` | The session has ended | Says so |
| `broken`, `protocol` | The page cannot go on; the message was none | Says so |

The version is the words' and the page's messages' together, `1.2`. A `hello` of another version gets `goodbye version` and
is not read further.

**They are lines and not JSON.** `hello` is what a stranger says first, and lines are read in ten lines of code that both ends
share, without a JSON library on the server. **ADR-R1.**

### 5.3 The page

Everything that happens to a page is a task of its UI thread, one turn after the other: the application's handlers, the
browser's messages, a connection that comes or goes. So a component is written as if it were alone, as in a browser. The
thread is a virtual one, and a handler may wait, for a database for one. Meanwhile this page answers nothing, and no other
is affected. After `busyWarning` the log says so once, with the handler's stack.

**It opens** for a valid ticket. The first batch is the whole page.

**It goes on.** When a connection breaks, the page is not told. It works on, and makes no batches while nobody shows them.
The browser comes back with the page's name and the last batch it has shown. What it has not shown is sent again, and then
what has changed meanwhile, as one batch. The browser for its part sends every message again that has not been answered; the
page takes each once. So nothing that was done is lost, and nothing is done twice.

**What is under way is limited.** At most 64 KiB of batches are on their way without the browser's word that it has shown
them; until then the page puts what changes into the next batch. A slow connection gets fewer and larger batches, not a
queue, and what the server keeps for a page that comes back is limited by the same number, unless one batch alone is
larger. **ADR-R2.** (The plan had kept
every batch that was not confirmed, and the whole page above a limit. This is simpler, and it helps before anything breaks.)

**It ends** when the browser says `bye`, after `grace` without a browser, with its HTTP session, when the deployment stops,
when it has too many nodes, when its first turn fails, and when the browser says what no player says. Its components are
unmounted in its own last turn, after a handler that may be running. A second connection for the same page takes it over,
and the first gets `elsewhere`.

**A handler that fails** goes to `errors`. The player says that it did not work, and the page goes on with whatever the
handler had changed.

## 6. The browser's side

`RemoteClient` opens the page in an element and keeps the connection. On the element, `data-remote-state` is `connecting`,
`connected`, `lost` or `over`, and `data-remote-reason` says why it is over, for the application's styles and tests.

### 6.1 Losing the connection

| After | |
|---|---|
| at once | The next attempt. Later ones after 250 ms, 500 ms and so on up to 10 s, each a bit at random, so that not every browser of a server that starts comes at the same moment |
| up to 1 s | Nothing is shown. What the user types stays, what they click is sent when the connection is back |
| 1 s | A notice. From now on a click does nothing: a user who has seen it does not expect an order from a minute ago to go out. What they type is kept |
| 5 s without an answer | A ping, since a network can go without a word. 10 s later the connection counts as lost |

The user's focus, the cursor and the scroll position stay, because no node is touched. `online`, a window that becomes
visible and a page from the browser's cache ask at once instead of waiting.

A WebSocket that never opens says nothing about why. So the player then asks for another start, and there 401, 403, a
redirect or a page of HTML mean that nobody is signed in any more.

### 6.2 The way back

A browser keeps a page for the way back only without a connection. On `pagehide` with `persisted` the player closes it and
says no `bye`; on `pageshow` it connects again, and within the grace period the page is where it was. Leaving for good says
`bye`, and the server ends the page at once.

### 6.3 Tabs

A page's name is in the window's memory and nowhere else. A duplicated tab has none and opens a page of its own.

### 6.4 What the player says

One line at the window's edge, `role="status"`, there from the beginning so that a screen reader hears it. It has the texts of
the first language that the browser asks for and `texts` has; English and German come along. The texts are in the start,
because they are for when there is no server. The style sheet has custom properties for the colours, and
`[data-remote-waiting]` for what waits longer than 100 ms.

### 6.5 A remote page in a page of the browser's

`remoteView("/_remote/app/start", "/app/customers")` in `scala-ee-remote-player` is a component like others. It asks for its
start by itself, opens the page when it is mounted and says `bye` when it is unmounted. That page has an address of its own,
which is nobody else's business.

**Without an address it follows the application around it**: `Route.lasting("/crm/*")(_ => … remoteView("/_remote/app/start"))`.
There are two routers then and one address. The application's owns the history: it tells the page where the user has gone, and
where the page goes the application's router goes. The page's entries for the head go into the application's
`DocumentHead` and leave it with the page. The route has to last, or each address would open another page.

Such an application needs no documents of its own. `setDocuments(false)` leaves all addresses to the server around it.

### 6.6 Addresses and the way back

What a page says of its address, its scrolling and the head is Scala EE UI's (its ARCHITECTURE 16.5). The player has three
places for a page: the window (`WindowPlace`), a route of an application around it (`ScopePlace`), and a corner of a page
(`Place`), where an address moves nothing but the page.

**Back is where the user was, scrolled as it was.** A browser restores that by itself when the document is there at once. Here
the page comes over the network and its lists later still. So the player keeps the places itself, by a name that it gives to
each entry of the history, and goes to the place again whenever the page has changed, until it is as long as it was, for five
seconds at the most, or until the user scrolls. That holds for an element around the page that scrolls in the window's place,
and for a document that is loaded again (`sessionStorage`).

**A place in the page is the browser's own way.** `<a href="#here">` makes an entry without the page. The player gives it a
name and tells the page.

## 7. Who may do what

### 7.1 Tickets and owners

A page belongs to the browser's HTTP session, by a random name that Remote keeps in it, and to the user. Nobody else reaches
it, not even with its name. The session's id is not used, so that it can change at the login.

A page opens for a ticket, which only the document and the start give out: until when it is valid (a day), signed for this
owner and this application with a secret of the process. It keeps somebody who can make a browser open a WebSocket from
opening pages, together with the check of the origin, which is Scala EE WebSocket's.

Without a user there is no document, no start and no handshake, all 403, unless `setAnonymous(true)`. A page of nobody's
belongs to whoever has its name, which is 128 random bits and leaves the server only in `welcome`.

### 7.2 The end of a login

A page ends with its session. `RemotePages.end(session)` and `endUser(user)` are for a logout that keeps the session and for
a user who is blocked.

**A session lives as long as its user works.** A container counts requests, and what goes over a WebSocket is none: somebody
who writes for an hour in one page would be signed out in the middle of it. So the player asks for `alive` while its user
does something, not more often than once in a third of the session's time, or in five minutes if that is shorter. A page that only changes by itself does not
ask, so that a screen nobody sits at is signed out as everywhere. **ADR-R6.**

**A page keeps what it was opened with.** A user whose rights change has pages with the old ones, unless the page asks, so
each action checks the rights itself, as a resource of a REST interface does.

### 7.3 What a stranger can cost

| Limit | |
|---|---|
| Pages of a browser, of the application | The next gets `limit` |
| Nodes of a page | It ends with `limit`, and the log says so |
| Messages | Read more slowly |
| One message | 512 KiB |
| Waiting for the page | 1 MiB |
| On its way to the browser | 64 KiB, and Scala EE WebSocket ends the connection of a client that reads nothing |

What a browser says is a stranger's word. The values of `hello` are checked for their form. An event for an element or a rule
that is not there does nothing. A number that cannot be ends the page of who sent it, and no other.

### 7.4 Services

A page runs on the server, so it calls a service as a method. What such a service expects around it is the container's, and
`RemoteScopes` is where the container comes in: it sees the request that the browser connects with, and gives each page a
scope that every turn of the page runs in, a timer's and a call's answer among them.

`RemoteCdi(container)` of `scala-ee-remote-cdi` does it for CDI. A component injects with `inject[T]`, as elsewhere.

| Beans | Live |
|---|---|
| application-scoped | as everywhere |
| session-scoped | those of the browser's HTTP session, the same that its REST calls see |
| request-scoped | one of each for a page, from its beginning to its end; the bean `HttpServletRequest` is `PageRequest.http` |

**A page is one long request.** Whatever takes its context for a short one holds what it holds for hours: a database's session
in a request-scoped bean would. A service that begins its transaction in the call is right. **ADR-R7.**

**An API's contract can be called too**, with the user's own cookies: `RenderRequest` of `scala-ee-ui-rest` takes
`PageRequest.headers`, as in a server render. Such a call goes through everything that an API has in front of it, filters and
the check of rights among them, and a direct call goes through none of that: the service has to ask itself. The address to call is the
one the server knows (`http.localAddr`, `http.localPort`). The `Host` header is the browser's word, and the cookies would go
where it says.

### 7.5 Files

They go over HTTP and not over the WebSocket, where one file would hold up the page. Each has an address with two random names,
the page's and its own, and only the page's owner gets an answer.

**To the user**: `RemoteFiles.current.download(name, type, bytes)` in a handler, or with a function that writes while the browser
loads. That function runs in the browser's request, outside of the page's turn and scope, so that a long export holds up
nothing. The file is always saved and never shown (`Content-Disposition: attachment`, `nosniff`), since what an application
hands out may be what a stranger sent in. It is there for five minutes and until it has been loaded whole; one that broke off
can be asked for again.

**From the user**: `fileUpload(file => …)` is `<input type="file">`. The player sends what is chosen at once, one file after the
other, with the name in a header, so that no log of addresses has it. The page hears of the progress and gets each file in a
turn of its own, when it is whole. It lies in `directory` until its field is gone, and `moveTo` keeps it.

| What a file can cost | |
|---|---|
| its size | `maxSize` of the field, else `maxFileSize`, and the deployment's `maxEntitySize` in any case |
| all files of a page | `maxFilesSize` |
| files offered and not loaded | 20 for a page |

Name and type are the browser's word. A name loses its directory, control characters and those that turn the direction of a
text. `accept` refuses by name and type and proves nothing about the content.

## 8. Checks

| Check | What |
|---|---|
| `remoteTests/testFull` | The server's end over real sockets: visitors that keep to the protocol, and others. sbt 2's `test` leaves out what it takes for unchanged |
| `npm/browser-tests` | The player and the server in Chromium, Firefox and WebKit, with a network between them that a test cuts, delays or silences |
| `npm/browser-tests/template.mjs` | The template as somebody gets it: a copy, `sbt run`, a browser |
| `playerCheck` | B-R1 |
| `reflectionCheck` | No reflection at run time in the published JARs |

## 9. Decisions

| | | Instead of |
|---|---|---|
| ADR-R1 | The connection's words are lines of text | JSON, for which the server's end would need a library |
| ADR-R2 | Limited batches under way, and none without a browser | Keeping every unconfirmed batch, and sending the whole page above a limit |
| ADR-R3 | An interruption is not shown for a second, and clicks in it count; afterwards they do not | Locking the page at once, which flickers in every tunnel; or keeping every click, which acts minutes later |
| ADR-R4 | A page's name lives in the window's memory | `sessionStorage`, which a duplicated tab copies: two tabs would fight for one page |
| ADR-R5 | The secret for tickets is the process's | A configured one: a page does not survive a restart yet, and a ticket without its page is worth nothing. R5 looks at it again |
| ADR-R6 | The player asks for `alive` while its user does something | Messages that keep the session alive, for which the container has no operation; or a session as long as its page, which never ends on a screen nobody sits at |
| ADR-R7 | A page is one request of CDI's | A request for each turn, which would lose a bean's state between two clicks and has no name for what a page keeps |
| ADR-R8 | The address changes when the page is there | With the click: the line would name what a slow server has not shown |
| ADR-R9 | Files go over HTTP to random addresses | Over the WebSocket, where they hold up the page; or to a servlet of the application's, which would not know the page |

## Appendix: revisions

| Draft | Date | |
|---|---|---|
| 0.1 | 2026-12-22 | The first: package R3 |
| 0.2 | 2026-12-22 | Package R4: 4.1, 4.2 and 4.4, `documents`, `scopes`, the files' limits, any address, `PageRequest.http`; 6.5, within an application of the browser's; 6.6, addresses and the way back; 7.2, a session lives as long as its user works; 7.4, services; 7.5, files; ADR-R6 to ADR-R9 |
