# Scala EE Remote: architecture

This is the architecture of the code in this repository: section 16 of Scala EE UI's document as it was at the commit
[`84badb7`](https://github.com/anjunar/scala-ee-ui/blob/84badb779de367e9b5b4308d99ec068d2c26de33/docs/ARCHITECTURE.md),
where the code comes from, with its number, which the code's comments name. It calls the library `scala-ee-ui-remote`; here
it is `scala-ee-remote`, with the package `com.anjunar.scalaee.ui.remote` as before. Every other section that it names (6.2,
9.4, 12.5 and so on) is one of that document. What the code says otherwise since it stands on Scala EE UI 1.3 is written here
as it is now: the rules of listeners (16.3, 16.4), the watches (16.8) and ADR-RE1.

---

## 16. Scala EE UI Remote

**[R]** A variant in which the UI logic runs on a server and a thin client shows it. The request planned it for 2027 and asked in 2026 for no more than room for it; the owner's roadmap of 2026-12-22 brought it forward. `scala-ee-ui-remote` is it, for the browser, on `master` for 1.2 **[V]** (E-UI23, ADR-UI20).

```scala
val ui = new RemoteUi(visit => new Document(visit.url, database))

@ServerEndpoint("/ui")
class UiEndpoint(ui: RemoteUi) extends RemoteEndpoint(ui)

// in the document's head
head.bind(RemoteClient.script(src = s"/${RemoteClient.fileName}", socket = "/ui"))
```

An application on Remote is one JVM project: pages of the browser's components, a server, and what the server has anyway, such as a database. It compiles nothing to JavaScript and has no REST interface between its page and its data. The browser gets one program of about 13 KB (Brotli; 15 KB with gzip), the same for every application. It knows no application, and of the components two alone, tables and windows, whose columns and edges follow the pointer (16.15).

What it is good for, and what not: pages for people who are connected, forms, lists, administration, everything that shows a server's data. Not a page that has to work without a connection, that answers a pointer while it moves (drawing, games), or that very many people use at the same moment: a page of each is in memory while they do (16.14). There the components run in the browser, as they do without Remote, and they are the same components.

### 16.1 What it stands on

The local architecture was built with room for it, and Remote took what was there:

| Remote needs | It is |
|---|---|
| The tree, the lifecycle and control flow on a JVM without a toolkit | The core is built for the JVM (G10) |
| The browser's components on a JVM | They run there since 1.2, for the server render (12.5) |
| One place where native operations leave the kernel | `HostElement` and the hosts of the browser module (6.2), of which Remote has a third implementation |
| One tree per client, each with a thread of execution | A turn (12.5): everything a tree needs hangs on its root (6.6) |
| A unit of transfer | A batch (9.4), and the turn around it |
| Components that do not read the native side | State flows from a control to a holder through events (9.5). The few that measure are named in 16.4 |
| Identity across the wire | Numbers that the backend gives its nodes once a browser has them (16.2). A component knows nothing of them |
| A container scope per session | A root may carry one (11.2) |

There is no Remote dialect: the DSL, the router, the forms, `dynamic`, `foreach` and the head are the browser module's, and Tier 1 runs on the third backend as on the others (18.1).

### 16.2 A page is a living tree

Each connection has a page of its own: a component tree on the server, mounted like a server render, that goes on living. The nodes are the string backend's, and each of them also knows what its browser has been told. A setter that changes a node notes it as changed; nothing is sent then. At the end of a turn the backend walks over the changed nodes and writes the difference between what the browser has and what the tree is by now. So a value that changes ten times in a turn is one operation, a node that comes and goes is none, and a list that is reordered moves its nodes: components keep their identity (6.10), and the browser keeps its elements with focus, selection and scroll position.

*No diff of two trees.* The nodes that changed are known, so a page with 10,000 rows costs what changed in it. *No template language.* What other systems find by comparing rendered templates, holders say themselves.

The first answer of the server stays an ordinary server render (12.2): fast, readable without JavaScript, with its status and its head for a search engine. Its tree is thrown away. The program connects, at once or when its user is there (16.14), the server makes the page again as a living one, and the program takes over the markup that is there: what is as the tree says stays untouched. Two reasons for making it twice: a visitor who never connects costs no memory, and the connection may arrive at another server than the first answer came from.

### 16.3 The protocol

JSON messages over a WebSocket. Both directions are queues with numbers. The page keeps each message until the browser has seen it, the browser keeps each event until the page is done with it, and after a loss each side sends again what the other does not have. Nothing is lost and nothing is done twice, however often a connection breaks. The browser tells no event before the page has answered its `open`, and the page takes the next number only: where one is missing it ends the connection, and the browser comes back and tells all of them.

| From the browser | |
|---|---|
| `{"open": url, "token"?, "last"?, "state"?, "cookies"?}` | First: a page at this address, or the one with this token, of which message `last` arrived, and what the page before has left behind (16.12). Of the cookies those alone in which lists keep their position |
| `{"n", "on", "type", "values"?, "news"?, "not"?, …}` | Event `n` at node `on`, or at the window where that is 0, with the control values that changed since the last one and what the watches tell (16.8), and what it says about keys, pointer and scroll position. `not` names the listeners on its way that it does not count for: a selector that it came from, or `""` for one that is still busy; `inner` says that it happened in something that the page knows nothing of (16.13). A long text comes as what is new in it |
| `{"n", "type": "#", "news"}` | What the watches tell, without an event |
| `{"n", "url"}` | Back or Forward led here |
| `+…`, `=…` | A part of a long message, and its last (16.13) |
| `{"seen": n}`, `{"ping": 1, "idle"?, "hidden"?}`, `{"leave": 1}` | Message `n` arrived, which an event may say as well; the browser is there, and for how many seconds its user has done nothing and not seen the page (16.14); the user goes for good |

| From the server | |
|---|---|
| `{"n", "token", "tree", "renew"?, "do"}` | A whole page, and after how many milliseconds to come over a new connection (16.9). Nodes are counted in the order of the document, on both sides, so none needs its number in the message |
| `{"n", "done"?, "do"?}` | Event `done` is finished; operations: insert or move, remove, text, attributes, styles, properties, listeners, address and back, scroll of the page and of an element, bring into sight, focus, cookie, a file to save, a watch and its end |
| `{"keep": text}` | For the page that follows (16.12); nothing any more if it is empty |
| `{"resumed": true, "done"}`, `{"failed": true}`, `{"pong": true}` | The page is still there; it cannot be made; the server is there |

A connection that the server closes says with its code what follows. The browser comes again, but not at once or not to the same page after these:

| Code | |
|---|---|
| 1008 | The page is over with its session: the document is loaded again (16.9) |
| 1009 | Its long texts are too long: `over` (16.13) |
| 1013 | The server has as many pages as it may have, or as many of this user or address (16.6). A page that waits for its user goes on waiting (16.14), another one tries again |
| 4001 | Nobody uses the page: `parked` (16.14) |
| 4002 | The page has failed again and again, and another one of it would: `over` (16.12) |

Where it does come again, it is after a quarter of a second at first, and after twice as long each time, up to 15 seconds. It begins anew only when a page has stood for ten seconds: one that is gone as soon as it comes is no success.

* **An event brings the values along.** A handler that reads a control sees what the user saw when they clicked. Values are applied before the handlers run.
* **The server knows what the user typed.** A value that comes back as the same is no operation, so an answer never overwrites what was typed after it.
* **A slow browser is not flooded.** After eight messages that it has not confirmed, changes wait on the server and shrink to their last state.
* **What arrives is not trusted.** An event counts only at a node that the browser has, that listens for it and that is not disabled; a `select` takes only what one of its options says; a message that is none of these ends the connection. What a style sheet or `hidden` keeps from being seen is in the page all the same, and hears: what somebody must not do is not in their page, or its handler asks. Nor does it take room for nothing (16.6). What a page shows and what its handlers do is decided on the server, so a page needs no second check of rights for an interface behind it. Its handlers are the interface, and check what they are given: `required` in a form is checked by the browser only, a validated form on the server.

### 16.4 The browser's side

`scala-ee-ui-remote-client` is a Scala.js program that is not published by itself: `scala-ee-ui-remote` carries it as text (`RemoteClient.source`), minified, with a file name that changes with it, so that a browser may keep it for good.

**What the browser does by itself cannot wait for a server.** A handler here runs when the browser has long acted, so `preventDefault()` in it comes too late, and in Remote it does nothing. What is to be prevented is declared where the handler is:

* `on("dragover", EventRule.prevent) { … }` for an event. `onSubmit` of the forms and the router's links declare it themselves.
* `on("keydown", Keys("ArrowDown", "Enter").prevent) { … }` for keys. Only these are prevented, and only these are told, so typing in a field with a shortcut sends nothing per key.
* `onWindow("keydown", Keys("s").withShortcut.prevent) { … }` for what happens anywhere in the window.

In a local page they do the same. A rule goes to the browser with the listener, and the browser applies it as the event happens. Many listeners have the same: a rule that has been said once is a number afterwards, which both sides count, so a table's row does not say again what the row before it said.

**An event says what it was**: `event.key`, `event.x`, `event.ctrl` and so on. It is the same local and remote; `event.raw` is the browser's event only where the handler is in the browser.

**What comes in runs goes in steps.** Of `scroll`, `mousemove`, `wheel` and others that come faster than an answer, the program sends the first and then the newest, once the server is done with the one before. Typing goes in the same way, and every 300 milliseconds at the most: the first key at once, the last for certain. Each such message has all that the field holds by then, so nothing is lost by it. Every field hears of its `input`, for its model, whether the page shows something of it or not, so this is most of what a page of forms says. Clicks, keys that a listener wants, `change` and submits go at once and all of them, and what waits goes before them: a handler of theirs finds in every field what the user had entered. That the browser has got a message it says along with its next event, or a second later. For 61 keys in seven seconds this is 49 messages in both directions instead of 183, and 4 KB instead of 10.

A listener that wants it otherwise says so: `throttle(50.millis)` for a field whose answer has to be there sooner, `throttle(0.millis)` for one that is told as fast as the server answers. The pause of `debounce` is the page's, but for an island's (16.13): the field tells its `input` for the model anyway.

**A component does not measure.** `getBoundingClientRect` has no answer on a server. The virtual lists are told what they need (16.8). An overlay is placed by the browser: where a component has it stay beside its anchor (`Watch.Anchor`), the server writes CSS anchor positioning (`anchor-name`, `position-anchor`, `position-try-fallbacks`), which all browsers have since January 2026 **(web)**. What needs the browser's own objects does not work in Remote:

| Does not work in Remote | Instead |
|---|---|
| Canvas, clipboard, WebAuthn, anything on `dom.*` | An island (16.13) |
| A plain file input: the page hears that one was chosen, not its content | `fileUpload` (16.11) |

**Where an element is says what it is.** The program makes an `svg` and everything in it in SVG's namespace, and HTML again below a `foreignObject`, as the parser does with the document's markup (ADR-RE3). So the protocol names elements and nothing else, and a page's first answer, which the parser has read, and what comes later are the same nodes.

**What it is at** stands at the document's root, `data-ui-remote`, for the application's style sheet: `connecting`, `connected`, `lost` while there is no connection, `parked` and `busy` (16.14), `over` (16.12, 16.13).

### 16.5 Address, Back and Forward

The router is the browser's (12.7) and its history that of the browser: a navigation changes the tree and is told as an operation, in the same message, so that address and page change together. Back and Forward are told as events. The program restores the scroll position. A link within the application is followed by the page if the user clicked it plainly; with a modifier, another button, `target` or `download`, or to another host, it is the browser's.

### 16.6 Lifetime

* **A page lives as long as its connection, and `keepFor` longer** (30 seconds). A browser that comes back in time finds the page as it left it, what happened meanwhile included. Its components are disposed after that, with everything that they own.
* **A page that nobody uses is parked** before that (16.14), though its browser still shows it.
* **After it, or after a restart of the server, the page is made again** at the address the browser shows. What the user typed and had not saved is not lost: the program puts it into the controls of the new page and tells it as if it was typed again, for controls whose `name` is unique. Other state is gone unless it is in the address or saved, or the page leaves it behind (16.12). A deployment is a restart.
* **`caller`** of the endpoint says who is asking (16.9). A page is given back only to the caller who opened it, over a token of 192 random bits. Which origins may connect is the WebSocket deployment's to say: by default the server's own, so that no other site's page opens one with the visitor's cookies.
* **`maxPages`** (10,000) limits the memory. A browser beyond it keeps the page as rendered and tries again, one with a page for everybody only when its user wants something (16.14).
* **`maxPagesEach`** keeps anybody from taking them all, `RemoteSettings.withMaxPagesEach(most)`; without it there is no such limit. A page counts for the user who is signed in, and else for the address that its browser has come from. A session would be no measure for visitors, since a program begins a new one with each page. Of an address of IPv6 the first 64 bits count, the network, whose other addresses its owner has as well. It counts from before it is made until it has ended, the 30 seconds without a connection included, and for the one that it began with, wherever its browser comes from later. A browser beyond the limit is refused as one beyond `maxPages`; no older page is ended for it, which would be somebody's other window. `whose` says it otherwise: a caller and an address, and `None` for whoever is not counted.
* **The address is the handshake's to say**, `RemoteHandshake.address`, since a WebSocket's handshake does not have it. `RemoteCdiHandshake` takes the request's `remoteAddr`. Behind a proxy that is the proxy's, unless the server takes it from what the proxy says (`ProxyPeerAddressHandler` of Scala EE HTTP); then all visitors together would have as many pages as one is to have, which is why the limit is not there by itself. A header like `X-Forwarded-For` is to be believed only where nobody gets past the proxy. A page whose address nobody knows is not counted.
* **What a browser tells takes no more room than it may.** Until it has a page a connection takes 200,000 characters, enough for an address, cookies and what the page before has left behind (16.12), and it is closed after 30 seconds without one. A page remembers long texts of its fields alone, `longestText` of them (4 million characters), and all pages together `mostText` (64 million), a message on its way included. Each has 65,536 for itself beyond that, so that nobody who fills the room keeps the others from their forms. The page of whoever is told that there is no room ends with 1013: its browser keeps what was written, and tells it to another page after some seconds. An address of more than 16,384 characters is none. The number of connections is the server's to limit (`ServerOptions.MaxConnections`).
* **A page takes so many events a second**, `RemoteSettings.withMostEvents(perSecond)`, 300 if nothing is said, and ten times as many at once. Nobody's hands are as fast, and the program sends what comes in runs only as fast as it is answered. The page of a browser that says more ends with 1013.
* **Several servers** need no shared state. A connection has to come back to its server only for the 30 seconds to be of use; otherwise it finds a new page.

**Threads.** A page has one turn at a time (12.5). A handler runs in a batch, in which nothing may wait, and Scala EE ORM refuses to load there. Work that waits is left to `RemoteUi.later`:

```scala
onClick { _ =>
  saving.set(true)
  later {
    database.session(Session.current.save(task))
    saving.set(false)
  }
}
```

It runs in the page's next turn, outside a batch, after the browser has been told what the handler did. The page's own events wait for it, no other page does: turns are virtual threads. A route's loader is a `Future`, which reads on a thread pool of the application's. A `Property` belongs to one page. What several pages show together each reads for itself, and a live query of the ORM (`database.live`) brings the news to each, through `later` too.

Since 2.2 a `RemoteUi` says its limits when it is made and how many pages end when it closes, to the `System.Logger` `com.anjunar.scalaee.ui.remote` with the level INFO.
One setting for `com.anjunar.scalaee` governs the whole family.

### 16.7 What it costs

Measured on 2026-12-23, on JDK 25, with 200 pages over real WebSocket connections, as what the heap holds after a full collection:

| A page | Heap on the server |
|---|---|
| A table over 100,000 rows, 14 of them seen | 640 KiB, and 950 KiB after a jump into its middle |
| The sample's first page: signed in, CDI, a list, a form's field | 100 KiB |
| A form with four fields in a document with a router, without its connection | 47 KiB |
| One row of a list, text alone | 0.7 KiB |
| A chart with 12 rows, a series of bars and one of lines | 56 KiB |
| Parked (16.14) | nothing |

The chart was measured on 2027-01-02, with Scala EE UI 2.1: the difference between a page with it and one without, both with a connection that has no socket. A place on its x axis with a bar and a tooltip is 2.2 KiB of it.

A connection is 50 KiB of it, most of that the buffers of Scala EE HTTP. Two fifths of the table are the properties of its cells and what binds them, which are the same in every page of the browser's own. So 1,000 tables that are used at the same moment are a gigabyte, and `maxPages` is to be chosen by the heap. Long lists belong into one of the virtual ones (16.8), whose rows are three screens however long they are.

The records of the first version, E-UI23 and E-UI24, have 1.7 and 2.8 MB for the same table, because a row of it had about 76 properties then and has some 30 now. How fast it is they say still: 2,000 pages open in 3 to 5 seconds, a change by one user is shown by all 2,000 after about 0.4 s, by another window after 2 to 42 ms. As a native image their application is 45 MB and needs no configuration. A local application pays nothing: Remote is an artifact of its own, and the browser module has gained a few methods for it (B-UI10).

### 16.8 Sizes and positions: the virtual lists

`VirtualListView`, `TableView` and `DataGrid` make the rows that are seen and no others, so they have to know how much room they have and how far the user has scrolled. Up to draft 0.21 they asked the DOM for it, and in Remote they showed what a server render shows and nothing more. Since draft 0.22 they work in Remote like in the browser **[V]** (E-UI24, ADR-UI21): scrolling, rows of any height, loading what is shown, sorting, selection and editing by click and by key, the menu of the columns, `scrollTo`, and the position kept over a reload.

**The lists ask for what they need.** `HostElement.onSize`, `onVisible` and `watch` have the browser look after something and tell it, first and then whenever it changes (Scala EE UI's 16.7). In a page of the browser's own the lists read the DOM; on a server they are told, and are the same code otherwise.

**What the browser tells.** `["w", number, kind, node..., [numbers]?]` begins a watch and `["w", number]` ends it. One `ResizeObserver` serves all of those for sizes and one `IntersectionObserver` those for what is in sight; what changed goes along with the next event, or as an event of its own, and is applied before any handler runs. These are the size of an element, whether it is in sight, a list's viewport with its rows, a table's columns with its header, which follows its body, how wide a column would have to be, and a window's place (16.15). A size that is not told yet is measured before any event is: a browser may scroll by itself for a row that has just come, and tell of that before its `ResizeObserver` tells of the row. A page that hears of the place first lets go of the row without knowing its height, gets it back with the next place, and the list never stands still. An event `scroll` says `top` and `left`. Of both the browser tells the newest only while the server is still busy with the one before, so a list that is scrolled by a hundred steps asks for a few screens of rows and not for a hundred.

**What the server tells.** `["m", n, top, left]` scrolls an element. The browser does not say it back: it knows where the server knows it to be, and tells the place only where that differs, because the content is shorter, or the user has gone on meanwhile. The rows stand one below the other between two empty boxes, as high as all that are not there. Where a row above the visible ones turns out higher than expected, the browser keeps what is seen in its place by itself, by its scroll anchoring; the program does it in a browser that has none (Safari). `scrollTo` of a list with rows of unknown height goes to where the row is thought to be, and `["v", row, list]` puts it under the upper edge once it is there.

**The rows are there before they are asked for.** A list on a server makes one screen more on either side. Whoever scrolls by less than a screen at a time sees rows at once, however far the server is; a jump into the middle shows the background until the answer is there. Rows whose height is not known are put where they are expected and corrected with the next answer, mostly before they are seen.

**What cannot wait stays in the browser.** The header of a table follows its body sideways, moved by the program. The keys of a table are prevented and told only where the table itself has the focus, which its rule says, so that a text field in a cell keeps its arrow keys. Tab is taken only while a cell is edited.

**A page is made again**, after a restart of the server, with its lists at the top; the browser leaves them scrolled where they were and tells their sizes and where they are, and the rows of that place come with the next message. A list with `crawlable` keeps its position in a cookie: the server says what to set, and the browser hands in these cookies, whose names begin with `ui-crawl-`, when it opens a page.

**What a browser says is not trusted here either.** A size counts up to 10,000 pixels in each direction and a position up to 10⁹, so that a made-up window does not become a page with a million rows in memory. A list whose frame has no height of its own grows with its rows, as in the browser, and stops there.

**A loader that reads a database** needs a thread pool of its own, like a route's loader (16.6): what a list loads it asks for in a batch, in which the ORM does not read.

### 16.9 The session, signing out, and CDI

A message over a WebSocket is no request: it brings no session, no user and no contexts of a container with it. What a page knows of them it has from the handshake of its connection, which is one.

**Who asks.** With `configurator = classOf[RemoteHandshake]` at the endpoint, a page's `caller` is a `RemoteCaller`: the browser's HTTP session and the user whom the application's security has set for the request. An application that knows its users in another way overrides `user`, or `RemoteEndpoint.caller` altogether.

**A page is over when its session is.** A handler that signs its user out calls `HttpSession.invalidate()`, as everywhere. The page looks after every event whether its session still is, and all pages do every two seconds, so the other windows of the browser follow. No listener has to be installed. It is the same when a session ends by itself, and when another user signs in within the same one: the pages of the one before end as soon as the new user's first page begins. `RemoteUi.end` ends the pages of the callers that the application chooses, such as of a user who is locked out.

**For good.** Such a page closes its connection with 1008 instead of 4000, which is also what the container does with the connections of a user whose session ends. The program then loads the document again, and the user sees what the application answers to somebody who is not signed in. A browser that was away meanwhile, or whose server has started anew, is refused by the application's security before it is connected, and is not told why: the program asks for the page's address, and where the server answers twice while it refuses the connection, it loads the document as well.

**A session does not end under a user who works.** What is said over a connection is no access to the session. So the server says with the page how often to come anew (`renew`, a third of the session's time, five minutes at most), and the program opens a second connection in that time if the user has pressed a key or a button, which takes over from the first without anything being seen. The handshake is an access, and is checked like the first one. Of a user who does nothing the session ends as in any application.

**What surrounds a page** is a `RemoteScope`, one for each, from `RemoteSettings.withScope`: it gives the page the environment whose turns run in it, and the root what components find there, and is closed once when the page has ended and its components are disposed. A handler that ends its own page has the scope until it is done.

**CDI** is the scope that `scala-ee-remote-cdi` brings. A page is one request that lasts: `RemoteCdi` begins a request context for it (Scala EE UI's `RenderScopes`) and attaches the context of the browser's session, whose state the handshake has kept. They are there in every turn of the page, a timer's and a `Future`'s included, and the request's beans end with the page and not with a connection. `HttpServletRequest` is the page's: its address and parameters, and all else of the request that the browser connected with. `RemoteCdi.first` gives the first answer the same surroundings, so a component injects the same way in both.

### 16.10 A page in a test

`scala-ee-remote-testkit` is a browser without a browser: a `TestPage` speaks the protocol of 16.3, keeps the tree that it is told, and does what a user does. A field is found by its label and a button by what it reads, as a user finds them; a click goes through the rules of the listeners like the program's `hear`, and does what a browser does by it: a tick changes, a form is sent, `Enter` presses its button, a field that is left says that it has changed. What no user could do fails and says why: a button that is disabled, hidden, or there twice. So does a link that leads away; one to a place on the page changes the address, and the page hears of it, as in a browser.

A call that does something returns when the page is done with it, since the protocol numbers events and says which are done. What a handler leaves to `later`, a timer or a service comes after that, and is waited for: `await` for any condition, and every lookup until there is such an element. No test sleeps.

There are two ways to a page. `TestBrowser(address)` is for the whole application on a server of its own: it asks for documents, sends forms, keeps its cookies, follows the document's `RemoteClient.script`, and so meets the deployment's sign-in, its sessions and its beans. `TestPage(ui)` is for a page alone, whose messages are calls. Both lose their connection and come back when the test says so, and `remake` is what a page goes through at a restart of the server. `leaveAlone` is a user who goes for a long time, and answers whether the page was parked by it; `wake` is that they are back.

It does not lay out: nothing has a size or a place, and a list shows the rows of its first height. What depends on that is for a browser's test.

### 16.11 Files, up and down

A file goes by HTTP, beside the page's connection: messages keep their pace while it is on its way, and a browser saves and sends files better than a program could. The servlet `RemoteFiles` is the application's to deploy, below the path that `RemoteSettings.withFiles` names.

**An address is all that joins the two.** Something of a page's gets one of 192 random bits, for as long as it is there: a download for five minutes, a field as long as it is in the page, both no longer than the page lives. A request is answered only if it comes with the page's own session, where the page has one, so an address that got out is of no use to anybody else.

**Down.** `RemoteFiles.download(name, type)(write)` in a handler tells the browser an address, `["d", address]`, and the program follows it as a link with `download`. `write` runs in the request for it and writes to the response's stream: nothing is kept in memory or on disk, and the page is free meanwhile. The answer is an attachment for certain, whatever type it has, and nobody stores it.

**Up.** `fileUpload(received)` is the browser's own field. The program sends what the user chooses, one file after the other, each as the body of a request with its name and its size in headers. The server writes it to a temporary file and tells the page how far it is, five times a second. `received` gets it in a turn of the page, outside of a batch as in `later`, and it is deleted afterwards, also when the page has ended meanwhile. `maxSize` and `accept` are checked on the server, before a byte is stored, and so is whether the field is disabled; the browser does not even send what is too large. A file's name and type are what the browser says: whoever reads the file finds out what it is. A file that did not arrive whole is a `problem` of the field and never reaches `received`.

What was chosen in the first answer, before the program ran, is sent once the page is connected. A file that is on its way when the server restarts is lost, and the user chooses it again.

### 16.12 What a page leaves behind

A page ends with its components: after a reload, after `keepFor`, with the server. What its user has entered and not saved must not. Scala EE UI knows what that is (its 12.9): the entries of a form over a model, and every value that a component asks for with `remembered`. With `RemoteSettings.withStates` the page's browser keeps it, and the page that is made again begins with it.

**The browser gets it soon after each change**, `{"keep": text}`, at the end of a turn and twice a second at the most; a page with large forms looks less often, so that this never takes more than a twentieth of its time. A page that ends says it once more, also when the server stops: `RemoteUi.close()` has to come before the connections are closed. So an orderly restart loses nothing that the page has heard of. The browser has it in the tab's `sessionStorage` and brings it along when it asks for a page, `{"open": url, "state": text}`.

**It is for one address and one user.** A page takes only what was left at its own path. In a page, going on to another path ends it; one that is loaded anew leaves it alone until it has something itself, since it may be the page for signing in, on the way back. Who signs in as somebody else in the same tab gets nothing.

**Nobody reads it but the server.** `EncryptedStates` closes it with AES-256-GCM and a secret of the application's, each state with a key of its own that is made from the secret and 16 random bytes, bound to the user and good for a day. What does not open is no state, and nothing is said of it. `RemoteStates` is the seam for another way.

**A form compares.** `scala-ee-remote-forms` writes for each form what the model was and what differs since, by the application's JSON mapper. In the page that follows, a model that is what it was has the entries before its fields are there; one that has them already was saved; one that somebody else has changed meanwhile is shown as it is now, and the user decides, by the notice that the form has of itself. New rows of a list come back as well. The program leaves the fields of such a form alone (`data-ui-entries`), where it would type again what is on the screen otherwise. Without the module, `remembered` values come back, and in a page that is still on the screen the fields with a name, as ever.

Never in it: a password, a code, a card's data, and any field with `Control.secret()`. It has 32,000 characters at the most, since the browser brings it in one message; beyond that the largest entry stays out. The first answer after a reload does not know it yet: what comes back is there when the page is connected.

**A page that cannot say what it remembers goes on**, and the failure goes to the environment's error handler like any other. An application that shows it to its user changes the page by that, which is a reason to look again. So a failure keeps to the pace of a success, twice a second at the most, and after ten of them in a row the page ends with 4002, if its user has done nothing in between. The browser does not come again by itself, since another page of the same would do the same: it shows what it has, `data-ui-remote` is `over`, and a reload begins anew.

### 16.13 Islands and long texts

An editor, a map, a drawing one moves about in: what draws at the speed of the hand runs in the browser, as a program of the application's or of a library. The page has an element for it, `island(…)` or, as a field of a form, `islandInput(…)`, and gives it properties and hears its events. That is Scala EE UI's own word for it (its 16.8), and a page says the same here as in the browser.

**For Remote an island is a field by its name with a hyphen.** It has a `value` if it wants to, and `disabled` and `readOnly` are looked at again on the server. What is in it is its program's: no node of it is counted, and a page that takes over a document leaves it alone. Its code is in the head as long as an island is there, `HeadEntry.module(address)`, and the application serves it like the program of Remote itself.

**What happens inside is the island's first.** The program of Remote hears of every event at the window before anybody else does, and lets go of one from inside an island until that has come out of it: an Escape that has closed the editor's own menu, and was stopped there, does not close the page's window. What comes out counts for the listeners as if it had happened at the island, but not for one that wants `onlySelf`.

**What happens inside wakes no page** that has nothing to do with it: the button that copies a code works while the page sleeps (16.14), and goes on sleeping. It has something to do with it where it listens to the island, for whatever event, to something of its own in the island, or for this very event at an element around it. A page that has lived has its rules in the browser. Of one that has not the server's first answer says it, by `data-ui-hears` at the island's element (Scala EE UI's 16.8). A sign of its user, for a page that waits for one, is given in an island as anywhere.

**It is asked for its value when somebody needs it.** To write down a document takes longer than a key. So the value goes when the pause of the island's listener is over, half a second for an `islandInput`, or with what the user does next; not with a scroll, or with a size that has changed.

**A long text goes once.** From 1024 characters on, both sides remember the text that a field came with, or that the browser told last. Of the next one it says how much of the beginning and of the end is as it was, and what is new between them, `[node, start, end, text]`: a sentence that is typed into a document of a megabyte is a message of a sentence. That is so for every field. A message of more than 16,000 characters comes in parts, `+…`, and the last as `=…`; the page answers each, so that nobody takes the connection for dead over a slow line, and no deployment has to raise the limit of its WebSocket. `RemoteSettings.longestText` is how much the long texts of a page may be altogether, 4 million characters. Beyond that the page ends with 1009, and the browser does not come again, since it would say the same; for all pages together there is another limit, beyond which it does (16.6): `data-ui-remote` is `over`, and what was written can be copied.

**A page that is made again leaves the island standing.** After a restart of the server it goes on as it is, with its cursor and what can be undone, and the new page gets its value. After a reload it is filled anew, and has its text if the form has (16.12).

### 16.14 Parked pages

A living page costs the server its tree. So there is one only while somebody uses it: the page of a document that is only read is never made, and that of a user who has gone is thrown away. The browser shows what it has either way. It is the same state, *parked*, and there is one way out of it: the page is made again, as after a restart of the server (16.6).

**When a page comes alive** the document says, since the server knows best who asks for it: `RemoteClient.script(src, socket, waking)`.

| `Waking` | The page is made |
|---|---|
| `AtOnce` | When the document is there. That is what holds if nothing is said |
| `OnSign` | With the first sign of a human: the pointer moves, a finger or a button goes down, a key, the wheel |
| `OnTouch` | When its user wants something of it: they click where no link is, enter or choose something, send a form, scroll a list. In an island only where the page listens (16.13) |

`RemoteUi.waking(isSignedIn)` answers with the first for who is signed in and with the second for everybody else, and from four fifths of `maxPages` on with the third. A robot gives no sign, so there is no list of robots. A link leads to the next document without a page, and a form with an `action` is sent by the browser: what works without JavaScript needs none. A page that is never to live leaves the program out. A document that waits says nothing of who reads it, so everybody may get the same one from a cache.

**The first click counts.** What a user clicks and sends before their page is there, and there is always a moment of that, also with `AtOnce`, the program keeps. The new page gets first what was entered and then the clicks, in their order. It gets them only if they mean the same as before: for each, what was clicked and what is around it, among others of its kind, has to read as it did. A list whose rows have moved up meanwhile hears nothing of it, for it would be the wrong row that is deleted. Nor is a form sent where one of the entries found no field any more. The user sees that nothing has happened, and clicks again. Of other events nothing is kept, and what an island says before there is a page nobody hears.

**A fold is the browser's, unless it is the page's.** A `details` that its user has opened before the page was there, or while it was parked, stays open: the tree of the new page says nothing of it, and an attribute `open` that it does not name is left alone. Where the page hears the `click` at the `summary`, it opens the fold itself, mostly with something in it that is not there yet. That one is closed again when the page comes, which then hears of the click. The other way round, a fold that the tree has open and its user has closed before is open again.

**When a page is parked** the browser knows and the server decides. With its ping, every 20 seconds, the program says for how long its user has done nothing, and for how long the window has not been seen. It does not while a file is on its way, or an event that the page has not finished. `RemoteSettings.withParking` says by the caller how long is too long:

| By `RemoteParking.byCaller` | Nobody does anything | Nobody sees it |
|---|---|---|
| Who is signed in | 30 minutes | 5 minutes |
| Everybody else | 5 minutes | 1 minute |

`RemoteParking.never` leaves every page alone, and `RemoteUi.keepOpen()` in a component that one, as long as the component is there: something is playing, or a wall shows what happens now.

**What comes back is what a restart leaves**: what is in the address, what was typed into controls with a name of their own, and, with `withStates`, forms and `remembered` values (16.12), which the page tells its browser before it goes. Everything else begins anew, such as an open menu. The page stands as it was until its user is at it again, and what they click then is kept as above. A page of somebody signed in comes back as soon as it is seen, so mostly before anybody has done anything. Back and Forward to another address wake it, a place on the same page does not. A page that the browser keeps whole while another one is shown (its back/forward cache) is parked at once.

**When there is no room**, a page with a rule goes on waiting, now for a touch in any case. If its user had wanted something, the state is `busy` for that: the application can say so. What they had clicked is dropped, and they try again.

*Cost.* A parked page is nothing on the server, and about 1 KB in the browser's program. *What it does not do:* a parked page shows what was true when it was left. If its user signs out in another window, it stands there until somebody is at it, and only then the document is loaded again. Where that must not be, `RemoteParking.never` keeps those pages alive, and they end with the session (16.9).

### 16.15 Columns and windows that are dragged

What follows the pointer cannot wait for an answer, so the program does it by itself (`Dragging`), and the page hears where things are. The components are Scala EE UI's as everywhere: on a server they write into the markup what the program has to know, and take what it tells as they take what a pointer does in a page of the browser's own.

| | The browser does | The page hears |
|---|---|---|
| The edge of a column | Sets its width in the table's own `--ui-w…`, which header and rows share, between the bounds of the column | The width, ten times a second at the most, since other columns may have to make room, and at the end |
| The header of a column | Marks where it would go, after five pixels; until then it is a click | The place, when the user lets go |
| A click twice on the edge | Measures the cells that are there | The width, for which the page has asked |
| The bar and the edges of a window | Moves it and makes it larger, and keeps it in sight | Left, top, width and height, when the user lets go |

A window is placed by the browser as well, in the middle or beside the one before, before it is seen first, and comes back into sight when the browser's window gets smaller. Escape ends each of them: a column that is carried goes nowhere, and a width or a window stays as it is at that moment.

**Who is right.** While the user has something in their hands, and until the page knows where they have put it, the page's own word on the same style is passed over: it was said without knowing. What the page has been told it does not say back (`showsStyle`), but for the width of a column, where its word is the last: columns that share the room of the table (`columnResizePolicy`) may not give as much. The program then goes no further than that. Without a connection everything can be dragged, and is told when there is one.

A page's own drag and drop, `on("dragover", EventRule.prevent)` and `on("drop")`, are events like any other, without the files and the data that a browser has with them. The test kit does not drag, since nothing has a place there; what a table does by key it does.

### 16.16 Not in it

JavaFX, Android and iOS as a remote client. The protocol knows elements and attributes; for a toolkit it would need a vocabulary of its own. Components of the page inside an island. A page that moves to another server.

---

## Decisions

**ADR-UI20 — Remote is a third backend of the browser's components.** Decision: section 16. The nodes of the string backend, which know what a browser has been told of them; one living tree per connection; both directions as numbered queues; one ready-made program for the browser. Reasons: the DSL, the router and the forms work as they are, and Tier 1 says so; the nodes that changed are known, so nothing is compared; a queue with numbers resumes exactly, which neither a new page nor a difference of states does; an application needs no Scala.js. Rejected: a DSL or templates of Remote's own, as other systems have, which would split the components in two; sending HTML and comparing it in the browser, which loses focus, selection and what is typed; keeping the first answer's tree for the connection, which costs memory for every robot and binds a visitor to a server; state serialised into the page or a store, which no component is written for; the program compiled by the application. Cost: `preventDefault()` in a handler does nothing in Remote and has to be declared (16.4); an application's deployment makes its open pages again (16.6).

**ADR-UI21 — In Remote the lists measure through what the browser tells.** Decision: 16.8. A seam under the lists, `HostElement.view`, `onResize` and `onFrame`, which the DOM answers with its own numbers and Remote with the last ones told; sizes and positions go along with the events; the server sends one screen more on either side. Reasons: the lists keep one implementation, with their selection, editing and loading; a browser that knows neither rows nor components stays as small as it is; the round trip is hidden as long as nobody scrolls by more than a screen at a time. Rejected: lists of Remote's own, or a list program in the browser that asks for rows, which would be a second implementation of all that a cell can do; all rows at once with `content-visibility`, which costs the server the memory of each; asking the browser for a measure and waiting for the answer, which a handler in a batch cannot. Cost: rows of unknown height move into place one round trip after they are made; a jump shows the background until the answer; a table's row is some 50 KB on the server while it is shown.

**ADR-RE1 — Remote speaks Scala EE UI's words, and has its own backend.** Decision, 2026-12-23: this backend stands on Scala EE UI 1.3 with its islands, and takes over what that says of events (`EventRule`), of sizes and places (`Watch`) and of the history (`PageHistory`), instead of putting the seam of ADR-UI21 back under the lists. Reasons: the components are written against those words and stay as they are, Ember's editor stands on the same release, and one version of the lists has to be kept right and not two. Rejected: a branch of Scala EE UI with the old seam, which every later change would have to be carried over to. Cost: the program says and hears more and has grown by 1 KB; it replaces ADR-UI21's `view`, `onResize` and `onFrame`. Scala EE UI opens two things for it: the nodes of its string backend, and the cookies of a render's root (its 16.11).

**ADR-RE2 — A page asks whether its session still is.** Decision: 16.9. The page reads the session after every event and with every sweep, and closes its connection for good when that is over; a session that has to live on is asked for by a new handshake. Reasons: whatever ends a session, a handler, a servlet, the time or another library, is seen the same way, and nothing has to be registered with the deployment; the handshake is the one place where the application's own security decides, also of who stays. Rejected: a session listener with a register of pages by session, which every application would have to install and which knows nothing of a user who changes; a request of the program's own to keep the session alive, which needs a servlet beside the endpoint; tickets of the document's that the connection redeems. Cost: another window follows within two seconds instead of at once, unless the container closes its connection, as Scala EE WebSocket does for a signed-in user.

**ADR-RE3 — The namespace of an element follows from its parent.** Decision, 2027-01-02: 16.4. The program makes `svg` in SVG's namespace, everything in such an element too, and HTML below a `foreignObject`. Scala EE UI decides it otherwise for the DOM, where the component says it (its ADR-UI23). Reasons: the parser goes by the same rule, so a page that is taken over and one that is made are equal; the protocol keeps its form, so a program and a server of the same protocol still understand each other; the nodes on the server know their name and need not know more. Rejected: a mark in the message, which each of a chart's hundred elements would carry; a list of SVG's names in the program, in which `a`, `title`, `style` and `script` are both. Cost: 74 bytes of the program, with gzip. MathML is not in it, and would be one rule more.

## Evidence

| | What | Where |
|---|---|---|
| E-UI23 | 44 tests on the JVM and on Node.js, Tier 1 on the third backend, 20 tests in Chrome with losses of the connection and a restart; an application as one JVM project; what a page costs | [evidence/E-UI23-remote.md](evidence/E-UI23-remote.md) |
| E-UI24 | The virtual lists: 9 tests on the JVM and on Node.js, the same 19 tests in Chrome for a list in the page and for one on a server, 7 more over a slow, a broken and a restarted connection; a table over 100,000 rows of a database | [evidence/E-UI24-remote-lists.md](evidence/E-UI24-remote-lists.md) |
| E-UI31 | A chart on a page: what a change of it sends, and what it holds | Scala EE UI, [docs/evidence/E-UI31-charts.md](https://github.com/anjunar/scala-ee-ui/blob/master/docs/evidence/E-UI31-charts.md) |

The first two were written in Scala EE UI's repository, on the seam as it was then, and name its commands. Here they are `sbt "remote/testFull; remoteJS/testFull;
browserTests/fastLinkJS"`, then `npx playwright test` in `npm/browser-tests`.
