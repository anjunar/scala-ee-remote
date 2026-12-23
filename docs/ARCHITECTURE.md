# Scala EE Remote: architecture

Draft 0.7, 2026-12-23. A member of the Scala EE family: pages of Scala EE UI that run on the server, for a browser that
shows them over a WebSocket. Decided by the owner on 2026-12-22. Ids: decisions `ADR-Rn`, budgets `B-Rn` (the plan's),
evidence `E-Rn`.

**Status.** The plan's packages R3 to R7 are built and checked. R3 (`docs/evidence/E-R3-runtime-and-player.md`): the
document, the player in the server's JAR, the endpoint, tickets, going on after an interruption, limits, goodbyes, and the
player as a component. R4 (`docs/evidence/E-R4-navigation-services-files.md`): addresses and the way back, a session that
lives as long as its user works, services from CDI, files. R5 (`docs/evidence/E-R5-pages-that-come-back.md`): a page that
is built again with what its user had entered, after a restart, a release, a reload, or a tab that was hidden for long. R6
(`docs/evidence/E-R6-tables-windows-gestures.md`): tables that scroll, columns and windows that are dragged. R7
(`docs/evidence/E-R7-islands-and-ember.md`): parts of a page that run in the browser, the editor Ember as the first. R8
(`docs/evidence/E-R8-hardening.md`): tests without a browser, `remoteCheck`, `sbt dev`, a security review, the load test, a
native image, phones. After R8 (`docs/evidence/E-R9-many-rows.md`): tables over a database of 100,000 rows and of a million.
0.9.0 is the first release, a preview.

## 1. Purpose and scope

An application that shows and edits its own data mostly has two halves: a client with its models, its calls and its
states of loading, and a server with the same models and the rules. For a back office much of that is work without a
use. Here a page is a component whose handlers run where the data is. The application needs no client, no REST interface for
its own pages, and no Scala.js in its build.

**What it is not for**: a page that many strangers read (every open page costs memory on the server), one that has to work
without a connection, and one that draws at the speed of the hand. Those are pages in the browser, and
`RemoteView` (6.5) shows a remote page within one of them.

| Belongs to | What |
|---|---|
| Scala EE UI, `scala-ee-ui-remote` | The page itself: recording a turn as a batch, the mirror of what the browser shows, the player's core that applies batches and reports events and fields (its ARCHITECTURE 16) |
| Scala EE UI Ember | The editor for documents, which `remote-ember` puts into a page (7.7) |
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
while, and a connection has at most one page. What is on the user's screen outlives the page: the browser keeps what the user
had entered, and the next page begins with it (5.4, 6.7).

## 3. The build

| Module | Platform | Published | What |
|---|---|---|---|
| `remote` | JVM | `scala-ee-remote` | 4, 5 and 7. Its JAR has the linked player |
| `remote-cdi` | JVM | `scala-ee-remote-cdi` | 7.4, for a deployment with `scala-ee-servlet-cdi` |
| `remote-ember` | JVM | `scala-ee-remote-ember` | 7.7. Its JAR has the linked editor |
| `remote-testkit` | JVM | `scala-ee-remote-testkit` | 8.1, for the tests of an application |
| `sbt-scala-ee-remote` | sbt 2 | `sbt-scala-ee-remote` | 8.2, `remoteCheck` for an application's build |
| `player` | Scala.js | `scala-ee-remote-player` | 6, for an application with a client of its own |
| `player-app` | Scala.js | no | The program that `remote`'s JAR has |
| `ember-island` | Scala.js | no | The program that `remote-ember`'s JAR has |
| `player-tests`, `remote-tests` | | no | The checks |

`shared` holds what both ends say about the connection (5.2) and is a source directory of both. `template` is an
application of its own.

The player is linked when `remote`'s resources are made, as a classic script. The Closure compiler makes it 33 KiB with gzip;
Scala.js has deprecated that compiler, and without it the player had 36 KiB when it had 19 with it. Both are within B-R1, 60 KiB (`playerCheck`).
A few things keep it small, and undoing one of them is easy to overlook: no `Map` and no `Vector` in what the player
reaches, no interpolated number that brings the formatter, no `split`, which brings a regular expression's whole engine
(7 KiB), no `sortBy`, which brings all of the collections (17 KiB), and texts read from the start as a plain JavaScript object.

`META-INF/native-image` names the two resources for a GraalVM native image (8.5).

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
| `islands` | none | The code of islands that the application gives out (7.6) |
| `grace` | 60 s | How long a page waits for its browser |
| `hiddenFor`, `idleFor` | 5 min, 30 min | How long a page runs that is hidden, or whose user does nothing (5.5) |
| `secrets` | none | `setSecretFile(path)` or `setSecret(secret, before*)`: what closes the state that the browsers keep (5.4). Without one, a restart loses what was entered and not saved, and the log says so |
| `stateLifetime`, `maxStateSize` | 1 day, 256 KiB | 5.4 |
| `formMapper` | made from the models | The JSON mapper that writes down a form's model (5.4) |
| `maxPagesPerSession`, `maxPages`, `maxNodes` | 20, 10 000, 50 000 | 7.3 |
| `maxMessageSize` | 4 Mi characters | How long one message of the browser's may be, all its parts together (5.2): the longest text that somebody enters |
| `maxMessagesPerSecond` | 200 | On the average, twice as many at once. More is read later, not refused |
| `busyWarning` | 10 s | 5.3 |
| `document`, `title`, `styles` | | 4.3 |
| `contentSecurityPolicy` | a strict one | 4.3. An empty text sends none |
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

It is `private, no-cache`: the browser may keep it for the way back, and asks before it shows it again. `setDocument` writes
another one around `head` and `body`.

**It goes out with a strict policy**, and nobody has to think of it: `default-src 'self'`, pictures also from `data:` and `blob:`,
no plug-ins, no other base, forms only to this server, and no other site may show it in a frame. There is no script and no
style in the text. What a page says of an element's style, the player sets by the style's own interface, which a policy
allows, and not as an attribute, which it refuses. So text that a stranger has brought in runs no script, whatever way it
came. An application that needs something from elsewhere, a font or a map's pictures, says the whole policy with
`setContentSecurityPolicy`; one whose proxy sends a policy says an empty text. Only an application that gives out an island
which writes styles into the document (`IslandCode.withInlineStyles`, 7.6) gets `'unsafe-inline'` for styles, never for
scripts. A document that shows a remote page within an application of the browser's (6.5) has that one's policy;
`script-src 'self'; style-src 'self'; connect-src 'self'` is enough there. **ADR-R18.**

A page at `/` answers every address that nobody else serves, files of the deployment included. An application gives its
files a prefix of their own, as the template does.

### 4.4 Under `/_remote`

| Address | |
|---|---|
| `/_remote/player-<hash>.js`, `.css` | For a year. The name of another version gets the current one with `no-cache`: a document from before an update finds a player |
| `/_remote/<island>-<hash>.js`, `<island>-<n>-<hash>.css` | The code of an island (7.6), in the same way |
| `/_remote/<name>/start` | The start of a page as JSON, `no-store` (5.2) |
| `/_remote/<name>/alive` | 204, for the session (7.2) |
| `/_remote/<name>/file/<page>/<file>`, `/upload/<page>/<field>` | 7.5 |
| `/_remote/<name>/socket` | The WebSocket; 426 for anything else |

One filter serves the deployment. For the handshake it finds out who calls, puts that on the thread, and lets the request
pass to Scala EE WebSocket's filter, whose configurator picks it up. So the application's authentication, which is in front,
sees the handshake as it sees every request.

## 5. The server's side

### 5.1 The connection

`RemoteSocket` is the endpoint, `RemoteLine` what it does. Frames of up to 512 KiB are read; a longer one ends the
connection with 1009, and the page waits. The player sends what is longer in parts (5.2). A connection that says no `hello` within 10 seconds is closed, and so is one that
says nothing for 150 seconds: the player says something every 25, and a browser in the background lets it once a minute.

**It never waits for the page.** What it reads it hands to the page's thread, so that a ping is answered while a handler
takes long. What waits there is limited to 1 MiB; beyond that it does not read, and TCP holds the browser back.

### 5.2 What the two ends say

Two kinds of messages. One that begins with `[` is the page's and is Scala EE UI's business (its ARCHITECTURE 16.2). The
others are words about the connection: the word, and a line `name: value` for each value.

| Word | From | Values |
|---|---|---|
| `hello` | browser, first | `version`, `ticket`, `address`, `language`, `zone`, `window`; coming back, `page` and `applied`; `state`, what the browser has kept; `hidden: yes` |
| `welcome` | server | `page`, the page's name; `lost: all`, when what the browser had kept is of no use, `lost: some`, when it was not everything |
| `state` | server | `data`, for the browser to keep instead of what it has; empty when there is nothing to keep. `lost: some` when not everything that the user has entered is in it (5.4) |
| `hidden`, `visible` | browser | The page is behind another tab, or in front again |
| `left` | server | Something the user had entered is kept, and no form of the page shows it |
| `ping`, `pong` | browser, server | |
| `failed` | server | A handler has failed; the page goes on |
| `bye` | browser | The window is closed or goes elsewhere |
| `goodbye` | server, last | `reason` |

| Reason | When | What the player does |
|---|---|---|
| `ticket` | It is too old, or from before a restart | Gets another start and tries again |
| `stop` | The server stops | Tries again until it is back, and gets the page built again |
| `parked` | Nobody has used the page for long | Waits for the user, and gets it built again |
| `gone` | Nobody came back within `grace` | It is not there to hear it. Coming back later it gets the page built again |
| `version` | The player is another version's | The same |
| `elsewhere` | Another connection has the page | The same |
| `limit` | 7.3 | Says so |
| `large` | A message is longer than `maxMessageSize` | Says that a text is too long, and leaves everything on the screen, to be copied. It does not send such a message at all |
| `login` | The session has ended | Says so |
| `broken`, `protocol` | The page cannot go on; the message was none | Says so |

**A long message goes in parts.** The first ones begin with `+` and the last with `=`, of up to 128 Ki characters each, and the
server answers each but the last with `pong`. So a document of a megabyte on a slow line is no silence that ends the connection,
and what is heard between the parts tells the player that somebody is there. Nothing else comes in between. **ADR-R15.**

The version is the words' and the page's messages' together, `3.4`. A `hello` of another version gets `goodbye version` and
is not read further.

**They are lines and not JSON.** `hello` is what a stranger says first, and lines are read in ten lines of code that both ends
share, without a JSON library on the server. **ADR-R1.**

### 5.3 The page

Everything that happens to a page is a task of its UI thread, one turn after the other: the application's handlers, the
browser's messages, a connection that comes or goes. So a component is written as if it were alone, as in a browser. The
thread is a virtual one, and what runs on it may wait, for a database for one. Meanwhile this page answers nothing, and no other
is affected. After `busyWarning` the log says so once, with the handler's stack.

**A handler is a batch of changes** (Scala EE UI, 9.4): who listens to a value hears of it when the handler is done. Nothing should wait in it, and
Scala EE ORM refuses to load there. `Remote.later { … }` is for that: the next turn of the page, outside of a batch, with the page's scope around it and its error
handler behind it. The browser shows before what the handler itself has changed, a button that is disabled for one. The same call brings news from
another thread into a page.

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

**It ends** when the browser says `bye`, after `grace` without a browser, when nobody uses it (5.5), with its HTTP session,
when the deployment stops, when it has too many nodes, when its first turn fails, and when the browser says what no player says. Its components are
unmounted in its own last turn, after a handler that may be running. A second connection for the same page takes it over,
and the first gets `elsewhere`.

**A handler that fails** goes to `errors`. The player says that it did not work, and the page goes on with whatever the
handler had changed.

### 5.4 What a page leaves behind

A page's components are gone with it. What the user had entered and not saved is not: the browser has it, and a page that is
built again begins with it. Scala EE UI knows what that is (its ARCHITECTURE 12.9): the entries of each form over a model, and
every value that a component asks for with `remembered`. Here is who carries it from one page to the next.

**The browser gets it soon after each change.** At the end of a turn the page looks at what it would lose, at most every
500 ms, and less often where the look takes long, so that it never takes more than a twentieth of the page's time. If something is different it sends `state`. A server that stops, and
a page that ends because nobody uses it, look once more and send it before the `goodbye`. So an ordinary restart loses
nothing. A server that is killed loses at most what was entered in the last half second before; and what the user typed into a
field that is on the screen not even then (6.7).

**What is in it**: the page's path, and for each form a JSON document by `formMapper` with what the model was when the form got
it and what differs since. It is what the page after this one compares with:

| The model in the next page | |
|---|---|
| is what it was | It has the entries, before its fields are there |
| has everything that was entered | It was saved. There is nothing to do |
| is the same record, and changed meanwhile | It is shown as it is now, and the user decides: "Use my entries" or "Discard" |
| is another record | They wait for theirs |

Which record it is, the mapper's identity says; a model without one is compared by what is in it. A new record has no identity, or
one that is made up for each page. A member that a release has added or removed says nothing about whether the model has changed, and what was
entered in one that is gone is left out, which the form tells the user. A version (`version`) is a member like others, so that an entity
which somebody has saved is one that has changed.

**Nothing is written over.** An entry goes into the model of the page and nowhere else. Saving is the user's click as ever, with
the version that the user has seen.

**It ends** when the form is saved and closed, or says `Form.saved()` and stays open; when the user discards it; when the user
goes to another path and no form of that page has asked for it; and a day after it was written.

**A form's mapper.** The built-in one writes any model that Reflection describes, with the identities that the mapper finds by itself. A model whose
members refer to records of a database needs one that takes a reference as it is, without asking the database: the README has the one
for Scala EE ORM. It must not validate, since what is half entered is not valid. A model that the mapper cannot write is left out, and the
log says so once.

**Nobody reads it but this server.** It is encrypted (AES-256-GCM), with a key that is made for each page from the secret,
and says for which application, user and path it is and until when. A state that is somebody else's is dropped without a word; one that is too old, or that was
written with a secret this server does not have, is `lost`, and the player says that not everything could be restored. `setSecret(secret, before)` changes the
secret without a loss.

**Several servers behind one address** have the same secret, and a proxy that keeps a browser with one of them: its HTTP session is there, its pages are, and
the ticket of its document is good there only. When that server goes, the next one builds the pages again as after a restart.

**Never in it**: a password, a code that is good for once, a card's data (the field's `type` and `autocomplete` say so), and any other field with
`Control.secret()`.

**How large**: 256 KiB as they go over the wire, more than a very large form has. What is larger loses its largest entry, and the log says which.
The browser is told that the state is not all (`lost: some`). As long as the page is on the screen, nothing is lost by that: the display gives
the next one everything it shows (6.7), as if nothing had been kept. When the document is loaded again there is no such display, and the player
says that not everything could be restored.

### 5.5 A page nobody uses

An open page costs memory, and tabs stay open for days. After five minutes behind another tab, or 30 without a touch, the server
sends the page's state and ends it with `parked`. On the screen it stays as it is, and with the first touch it is built again. Not parked is a page that
is busy, one whose user is sending or loading a file, and one with a component that says `Remote.keepOpen()`: a display on a wall,
or work whose end the user waits for.

**With too many pages, a hidden one goes** before a new one is refused: of the same browser's, or of all where all are too many, the one
that nobody has seen for the longest time. `limit` is for the case that none can go.

### 5.6 The end of the server

When the deployment stops, no page is opened any more, and each one that is open sends its state and `goodbye stop`. The deployment waits
for them, two seconds at the most: a handler that takes longer keeps the others from nothing. The players try again at once and then less and less often (6.1), so that the next server has its
users back within seconds, each page built again (6.7).

## 6. The browser's side

`RemoteClient` opens the page in an element and keeps the connection. On the element, `data-remote-state` is `connecting`,
`connected`, `lost`, `parked` or `over`, and `data-remote-reason` says why it is over, for the application's styles and tests.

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
says no `bye`; on `pageshow` it connects again, and within the grace period the page is where it was, afterwards it is built
again. Leaving for good says `bye`, and the server ends the page at once.

### 6.3 Tabs

A page's name is in the window's memory and nowhere else. A duplicated tab has none and opens a page of its own. What the page
had to keep is in `sessionStorage`, for a document that is loaded again. A duplicated tab gets a copy of it: it begins with the same
entries, and from then on each has its own.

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

### 6.7 A page that is built again

The browser comes back, and the server has the page no longer: it was stopped, the page was parked, or the way back took longer than
`grace`. Then `hello` with the address and the kept state opens another page, without a word to the user.

**What is on the screen stays there** until the new page can take its place. The new one is played into an element that is not
shown, and is shown when it has everything that has to go there: the field with the cursor, the fields that the user has filled in, the
places that are scrolled, and at least half as much text. That is for a page whose lists come later. After 700 ms it is shown in any case.

**Then it gets what only the browser knew**: what was typed since the state that the server sent last, a password that is still in its
field, what is in fields outside of a form, the cursor with its selection, and how far everything is scrolled. An element is found by its
`id`, a field by its `name` and which one of that name it is, anything else by its place. A value goes in as if it was typed again, so that
the page hears of it. What has no place yet is tried again with each change for five seconds, and scrolling only until the
user scrolls. An island (7.6) gets its value, and what it says of itself with `IslandElement.view`,
where its cursor is for one. It begins anew with that: what an editor has besides, its history of changes, is gone.

**What was typed waits where the form waits.** If somebody has saved the record meanwhile, the form shows theirs, and a value from the screen
is an entry like the others: it goes in when the user takes the entries over.

**What the user is told**: nothing, if everything is there. After a reload the form says "What you entered and had not saved is back", with
"Discard", as nobody expects that of a page that is loaded again. If something is lost, or no form shows what is kept, the player says so.

**A page that cannot be shown with what was kept** within its first ten seconds, forgets it, so that loading it again helps.

### 6.8 What follows the pointer

A handler on the server is 20 to 200 ms away, and a hand notices 20. So the player drags by itself what a user drags: a
table's columns, a window by its header and its edges. It scrolls tables and lists, keeps a header above its columns, an open list at its
field and a window in sight, and tells the page how it ended. What the page has to say of a width or a place while the user has
it in hand waits (Scala EE UI's ARCHITECTURE 16.7; ADR-R14).

The rows of a table are the server's. It is told how far the table is scrolled, at most every 50 ms and not before it has answered
the last time, and sends the rows that are seen with some around them. Who scrolls faster than the network sees empty space for as long as
the way there and back takes.

## 7. Who may do what

### 7.1 Tickets and owners

A page belongs to the browser's HTTP session, by a random name that Remote keeps in it, and to the user. Nobody else reaches
it, not even with its name. The session's id is not used, so that it can change at the login.

A page opens for a ticket, which only the document and the start give out: until when it is valid (a day), signed for this
owner and this application with a secret of the process. After a restart the player gets another one by itself. It keeps somebody who can make a browser open a WebSocket from
opening pages, together with the check of the origin, which is Scala EE WebSocket's.

Without a user there is no document, no start and no handshake, all 403, unless `setAnonymous(true)`. A page of nobody's
belongs to whoever has its name, which is 128 random bits and leaves the server only in `welcome`.

### 7.2 The end of a login

A page ends with its session. **And when somebody else signs in within the same one**: with the first request that has another
user, the pages of the one before end with `login`. A request that has no user says nothing: its token may have run out, and the
next one brings another. `RemotePages.end(session)` and `endUser(user)` are for a logout that keeps the session and for
a user who is blocked.

**A session lives as long as its user works.** A container counts requests, and what goes over a WebSocket is none: somebody
who writes for an hour in one page would be signed out in the middle of it. So the player asks for `alive` while its user
does something, not more often than once in a third of the session's time, or in five minutes if that is shorter. A page that
only changes by itself does not ask, so that a screen nobody sits at is signed out as everywhere. **ADR-R6.**

**A page keeps what it was opened with.** A user whose rights change has pages with the old ones, unless the page asks, so
each action checks the rights itself, as a resource of a REST interface does.

### 7.3 What a stranger can cost

| Limit | |
|---|---|
| Pages of a browser, of the application | A hidden one is parked (5.5); the next gets `limit` where none can be. Who comes without a session, which `anonymous` allows, is held by the second number only |
| What a page keeps in its browser | 256 KiB; the server keeps nothing of it |
| Nodes of a page | It ends with `limit`, and the log says so |
| Messages | Read more slowly |
| One message | `maxMessageSize`, 4 Mi characters; a frame 512 KiB; a JSON value 200 levels |
| Long texts that the page keeps of its fields | `maxMessageSize` for all of them together, else `large` |
| Rows that a table makes | As many as go into 16 384 by 8192 pixels, however large a window the browser says it has |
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
| files that a page has taken | 1000, empty ones too |
| an export that is written while the browser loads | For one request at a time; another one for the same file gets 409 |

Name and type are the browser's word. A name loses its directory, control characters and those that turn the direction of a
text. `accept` refuses by name and type and proves nothing about the content.

### 7.6 Islands

Some parts of a page cannot run on a server: an editor for documents, a drawing, a map. They run in the browser, as an element
that a program of its own fills. The page has the element, its properties, its events and its value; what that is, is Scala EE UI's (its
ARCHITECTURE 16.8). Here is how its program gets there.

```scala
object Charts:
  val code = IslandCode("charts", getClass, "/com/example/charts.js", "/com/example/charts.css")

RemoteSettings().addIslands(Charts.code)

island("sales-chart", Charts.code.entries*) { give("points", points) }
```

**An `IslandCode` is one program and its style sheets, from the class path.** So a library can have an island in its JAR, as `remote-ember`
does, and an application needs no Scala.js for it. The files go out under `/_remote`, with gzip, by a name that changes with what is in them,
and for a year. The browser loads them with the first page that has such an island, and once, also when it shows the page within an application
of its own (6.5): a program that defines an element cannot be taken back, so it stays.

**The application names what it gives out** (`addIslands`). A page with an island that is not named ends with `broken`, and the log says what is
missing: found with the first look at the page, and not by a user in front of an empty box. Two different codes of one name are refused by `install`.

**A program that writes `<style>` elements says so**, with `withInlineStyles`, and the applications that give it out get a policy that lets it (4.3). One
that has its styles in a file, or in a style sheet that it constructs, needs nothing.

**What an island says is a stranger's word**, as that of every field. Its value is a text, and whoever stores it reads it first.

### 7.7 Documents: the editor Ember

`scala-ee-remote-ember` has the editor of Scala EE UI Ember as a field of a form:

```scala
RemoteSettings().addIslands(EmberInput.code)

form("offer", offer) {
  emberInput(_.text) { label("The offer's text"); pictures("/service/pictures") }
}
```

The value is the document as Ember's JSON, and an empty text as long as nobody has written anything. `label`, `language`, `fullRibbon()`, `pages()`,
`theme` and `pictures` say how the editor is, `editable` and the checks are every field's. The program has 736 KiB with gzip and is in the browser's cache
from then on; the player does not grow by it.

**The page learns of a change in a pause**, half a second after the last key, or with the next thing the user does. From the second time on it gets what is new
(Scala EE UI's ARCHITECTURE 16.8): a new document has 23 KB of JSON before the first word, nearly all of it Word's styles, and a sentence that is typed into it then is a message
of 68 bytes.

**The server reads the document before it stores it.** `scala-ee-ui-ember-document-formats` runs on the JVM and refuses what is no document of the same profile, with limits for its size;
it also makes the HTML for a mail or a print. `TestDocuments` in `remote-tests` is that in fifteen lines. The module does not depend on it, since not every
page needs it. A document with `pages()` has sections, so its profile there needs them too.

**Pictures** go to an address of the application's: a `POST` with the picture, its type and its name, answered with the address that the document gets. It is
the application that knows where pictures live, who may see them and how large they may be. The content type makes the request one that a
browser does not send from another site without asking first; the application's own protection against forged requests counts as for its other addresses. Without `pictures` the user can name addresses only.

**A document that Ember cannot read is not shown** and not changed: the island says so in its place, and the page hears of it with the event `failed`.

**What it does not do.** After a restart the document is there with every letter and the cursor where it was, and the editor begins anew: no undo of what was
before. Two users in one document do not see each other; who saves last is told by the record's version.

**Ember writes some of its styles into the document by itself** (3.7), so an application that gives it out allows styles in the document (4.3). Its scripts
are held as strictly as everywhere. Give it an application of its own (`setName`) if the others are to stay without it.

## 8. Checks

### 8.1 A page in a test

`scala-ee-remote-testkit` uses a page as its user does, without a browser and without a network, in the application's own process:

```scala
val page = RemoteTestKit.open(new Counter)
page.field("Name").enter("Ada")
page.button("Save").click()
assert(page.text.contains("Saved"))
page.resume()                                  // the server was started again
```

**Everything but the browser is the real thing**: the deployment with its sign-in and its container (`RemoteTestKit.deploy(info)`), the page's
turns and its scope, the words, the batches, the state that goes out encrypted and comes back. In the browser's place is `Screen` of Scala EE UI
(its ARCHITECTURE 16.9), which plays the same batches with the same player. So a test finds what a component's own test cannot: a value
that does not survive a restart, a service that is not there in the second turn, a handler that asks the browser's event. **ADR-R19.**

**A test does what a user can do.** It finds an element by what a user reads, and what nobody could click, because it is hidden, disabled or under
nothing, is refused. A call returns when the page has heard and answered it; what comes later, `await` waits for. What fails in a handler fails the
test. Besides there are `back`, `forward`, `attach` and `takeFiles` for files, `disconnect` and `reconnect` for the network, `resume` for a page that is built
again, and `ending` for the reason with which one has ended.

**What it does not have**: a layout, style sheets, the programs of islands, and a browser's own ideas about focus and events. That is for a few tests in browsers.

### 8.2 What the compiler lets through

A page on a server compiles against Scala EE UI, and that knows the browser. So `dom.window.alert` compiles, and fails when the first user comes there. And
an `object` with a variable is a good place in a browser, where it has one user, and a leak between all users on a server.

`remoteCheck`, of the plug-in `sbt-scala-ee-remote`, reads the class files of the application and of the modules it depends on in the same build, and finds

- calls into `org.scalajs.dom` and `scala.scalajs.js`,
- `preventDefault`, `raw` and `underlying`, which on a server come too late or have nothing to give,
- variables, reactive values and mutable collections in an `object`.

It runs before `test`, `package` and `run` (`remoteCheckOn`), and says the file, the line, why, and what to do instead. What is right nevertheless, a
module that runs in both places and asks where it is, goes into `remoteCheckAllowed` with a reason, and an entry that nothing needs any more fails as well. **ADR-R20.**
What it does not see is what a library does, and a collection of an `object` that is behind another type.

### 8.3 While an application is written

`sbt dev` of `sbt-scala-ee-dev` 1.2 builds, starts the server, and starts it again after each change. A page needs nothing for it: it is
built again as after any restart (6.7), so the form that was half filled in is there, with the change. With `devCheck := remoteCheck.value` the findings
of 8.2 are shown over the page. The template has both.

### 8.4 Under load

`load/run.ps1` starts the test server and `LoadRun`, whose users work as people in an office do: they search a customer among a thousand, letter by letter,
open one, change the name and save. They speak the protocol and show nothing. The server has four P-cores of an i7-14700KF (8 threads) and 2 GiB, the users
the E-cores. The page has a table of 25 rows with six columns.

| | 1000 users at work | 5000 users at work |
|---|---|---|
| Events a second | 1595 | 7866 |
| Processors of the server's | 0.43 | 1.49 |
| The answer, median / 99 % / the last | 0.2 / 1.9 / 30 ms | 0.3 / 44 / 93 ms |
| Memory for a page | 156 KiB | 155 KiB |
| To the browser for an event | 1.1 KB | 1.1 KB |
| Threads of the server's | 22 | 22 |

**One browser that floods** gets through some 230 messages a second and not more, and 1000 others at work do not feel it: their median stays at 0.2 ms, 99 % at
2.2. The line that is read more slowly is its own (7.3).

**When the network goes for 2000 at once**, all of them have their page back over another connection 0.6 s after they begin to ask, the same page with
what is in it. The system refuses some hundred connections of so many in one moment, and the player asks again after a pause that is not the same for all.

**Pages leave nothing.** 10 000 are opened, used and closed, 2000 a second, and the server has as much memory in use as before. That needs what the test
found: with CDI, each request and each page left some 700 bytes in the container, in Scala EE Servlet 1.0.0 and 1.1.0 too. It is corrected
here, in Scala EE UI 1.2 and in Scala EE Servlet 1.1.1. With an older Servlet a server of 50 000 HTTP requests a day keeps 35 MB a day until it ends.

The numbers are from a machine on which other builds ran now and then. The medians repeat; 1000 users took between 0.35 and 0.69 processors, and the last
answers are the machine's more than the server's (E-R8).

**A table over a database of 100,000 rows** (E-R9) shows its middle, its end or another order in 45 to 60 ms, and in 100 with a line of 40 ms. The page
asks for the rows that are seen and those of a screen more on either side, so that its edge is not empty while the wheel turns, and keeps 838 KiB after a jump.
The limit is the browser's, which makes no element of any height: 559,000 rows of 32 pixels in Firefox, a million in Chromium and WebKit.

### 8.5 As a native image

The test server with everything in it, CDI, forms, files and the editor Ember, is built by `npm/browser-tests/native.mjs` in a minute and is one file of 63 MiB. It needed no
configuration but the names of files: the modules name theirs, and **an application names the programs of its own islands** in a `reachability-metadata.json`.
Whoever forgets it reads that at the start. The same browser tests pass against it, all 76 in Chromium.

| 1000 users at work, 2 GiB | Native image | JVM |
|---|---|---|
| Listens after | 0.11 s | 0.72 s |
| The machine's memory, at the start / at most | 31 / 417 MiB | 216 / 891 MiB |
| The answer, median / 99 % / the last | 0.3 / 84 / 240 ms | 0.3 / 12 / 51 ms |

The difference at the end is the garbage collector: a native image on Windows has the serial one, which stops all pages while it works. `--gc=G1` is for Linux.

### 8.6 The checks of this repository

| Check | What |
|---|---|
| `remoteTests/testFull` | The server's end over real sockets: visitors that keep to the protocol, and others; and the test kit. sbt 2's `test` leaves out what it takes for unchanged |
| `sbtScalaEeRemote/testFull`, `remoteTests/remoteCheck` | What `remoteCheck` finds and what it does not; the test application by its own rules |
| `npm/browser-tests` | The player and the server in Chromium, Firefox and WebKit, with a network between them that a test cuts, delays or silences, and a server that it stops, kills and starts; as a phone with a finger too. Each document has its policy (4.3), and a check fails when the browser has refused something |
| `npm/browser-tests/native.mjs` | The same server as a native image, for the same checks (8.5) |
| `npm/browser-tests/template.mjs`, `dev.mjs` | The template as somebody gets it: a copy, its test, `sbt run`, a browser; and `sbt dev` with a change while a form is half filled in |
| `load/run.ps1` | 8.4 |
| `playerCheck` | B-R1, and the size of the editor |
| `reflectionCheck` | No reflection at run time in the published JARs |

## 9. Decisions

| | | Instead of |
|---|---|---|
| ADR-R1 | The connection's words are lines of text | JSON, for which the server's end would need a library |
| ADR-R2 | Limited batches under way, and none without a browser | Keeping every unconfirmed batch, and sending the whole page above a limit |
| ADR-R3 | An interruption is not shown for a second, and clicks in it count; afterwards they do not | Locking the page at once, which flickers in every tunnel; or keeping every click, which acts minutes later |
| ADR-R4 | A page's name lives in the window's memory | `sessionStorage`, which a duplicated tab copies: two tabs would fight for one page |
| ADR-R5 | The secret for tickets is the process's; the one for what the browser keeps is the application's | One configured secret for both. A ticket is made anew without a loss, so that a stolen secret opens nothing by itself |
| ADR-R6 | The player asks for `alive` while its user does something | Messages that keep the session alive, for which the container has no operation; or a session as long as its page, which never ends on a screen nobody sits at |
| ADR-R7 | A page is one request of CDI's | A request for each turn, which would lose a bean's state between two clicks and has no name for what a page keeps |
| ADR-R8 | The address changes when the page is there | With the click: the line would name what a slow server has not shown |
| ADR-R9 | Files go over HTTP to random addresses | Over the WebSocket, where they hold up the page; or to a servlet of the application's, which would not know the page |
| ADR-R10 | The browser keeps a page's state, encrypted | The server, in a file or a database: it would have to be shared between servers, tidied up, and secured as the data of all users; and "parked" would cost memory again |
| ADR-R11 | The state is what the user entered, against what the model was | The whole model, which would bring back what somebody else has changed; or the page's tree, which no release after this one could read |
| ADR-R12 | The state goes out after each change | Only before an orderly end: a server that crashes sends nothing |
| ADR-R13 | The page that is built again is shown when it can take the place | In place, which would show it empty first and lose the cursor |
| ADR-R14 | The player drags columns and windows by itself, by what the elements say of themselves | A message for each move, which lags behind the hand by the way to the server; or an application's JavaScript in the page, which is what islands are for (7.6) |
| ADR-R15 | Long messages go in parts, each of them answered | Larger frames: on a slow line the connection would count as lost in the middle of one; or a value over HTTP, which would arrive before or after the events around it |
| ADR-R16 | An island is a custom element with a text for a value, and its program a file that the application names | Components that run on both sides, which would need the application's classes in the browser and a build with Scala.js; or any script by its address, which a strict policy refuses and nobody finds when it is gone |
| ADR-R17 | The editor is a module of its own with its program in the JAR | In the player, which would grow by twenty times for pages that have no document; or left to each application, which would then need Scala.js |
| ADR-R18 | The document has a strict policy by default, and an island that needs more says so | No policy and a sentence in the documentation, which nobody reads before the first finding; or `'unsafe-inline'` for everybody because one editor needs it |
| ADR-R19 | A page's test runs in the application's own process, by the protocol's messages, with a browser that is none | Playwright for everything, which needs a server, a port and seconds for each test; or a test of the component alone, which passes where the page fails after a restart or by the wire |
| ADR-R20 | `remoteCheck` reads class files, and what it finds stops the tests, the package and the run | A rule in the documentation; or a check of the sources, which does not see what a macro or an `inline` has put there |

## Appendix: revisions

| Draft | Date | |
|---|---|---|
| 0.1 | 2026-12-22 | The first: package R3 |
| 0.2 | 2026-12-22 | Package R4: 4.1, 4.2 and 4.4, `documents`, `scopes`, the files' limits, any address, `PageRequest.http`; 6.5, within an application of the browser's; 6.6, addresses and the way back; 7.2, a session lives as long as its user works; 7.4, services; 7.5, files; ADR-R6 to ADR-R9 |
| 0.3 | 2026-12-22 | Package R5: 5.4, what a page leaves behind; 5.5, a page nobody uses; 5.6, the end of the server; 6.7, a page that is built again; the words `state`, `hidden`, `visible` and `left`, the reason `parked`; the settings for it; ADR-R5 anew, ADR-R10 to ADR-R13 |
| 0.4 | 2026-12-22 | Package R6: 6.8 new, what follows the pointer; 1, what it is not for; 3, the player's size; ADR-R14 |
| 0.5 | 2026-12-23 | Package R7: 7.6 new, islands; 7.7 new, the editor Ember; 5.2, long messages in parts, `large`, what `lost` says; 5.4, a state that is not all; 4.1, `islands`, `maxMessageSize`; ADR-R15 to ADR-R17 |
| 0.6 | 2026-12-23 | Package R8: 8 anew, tests without a browser, `remoteCheck`, `sbt dev`, load, native image; 4.3, the document's policy; 7.2 and 7.3, what the security review changed; 5.4, several servers; ADR-R18 to ADR-R20 |
| 0.7 | 2026-12-23 | 5.3, `Remote.later`; 8.4, a table over a database of 100,000 rows and of a million; the released versions of the other members |
