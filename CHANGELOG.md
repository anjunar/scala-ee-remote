# Changelog

## 2.2.0 (unreleased)

* **A start-up log**: a `RemoteUi` tells the `System.Logger` `com.anjunar.scalaee.ui.remote` its limits when it is made, and how many pages end when it
  closes. The level of `com.anjunar.scalaee` sets that of the whole family.

## 2.1.0 (2027-01-02)

* **SVG on a page**: the browser's program makes an `svg` and what is in it as SVG, and HTML again below a `foreignObject`. It made HTML elements of those
  names, which show nothing. The protocol is the same, and the program has grown by 74 bytes with gzip.
* **Charts on a page**: with that, the charts of `scala-ee-ui-browser-charts` live on the server as any other component. A bar that changes is one message of some
  150 bytes; what is under the pointer and every change of size are the style sheet's and say nothing to the server. The sample has one, at `/sales`.
* **It is built with Scala EE UI 2.1.0**, which has SVG's elements and the charts.
* **A `select` takes what one of its options says**, and nothing else, as a browser does: `value` of the option, or its text where it has none. A disabled
  option is none.
* **A disabled `fileUpload` takes no file**: it is a problem, `NotAccepted`, as one of another kind.
* **A limit for the events of a page**: `RemoteSettings.withMostEvents(300)`, which is the default, a second, and ten times as many at once. The page of a
  browser that says more ends with 1013, and it comes back later.
* The documentation says what a page has to expect of hidden elements, and of the name and the type of a file.

## 2.0.1 (2026-12-28)

* Incorporate the per-user page limits, island wake-up behavior, recovery backoff and page-anchor test-kit fixes from the parallel 0.11.0 release, with Scala EE UI 2.0.1.

## 2.0.0 (2026-12-28)

* Align Remote and its server-side form, CDI and test-kit integrations with Scala EE UI and the Scala EE 2.0 family.

## 0.11.0 (2026-12-26)

* **A limit for the pages of one user or address**: `RemoteSettings.withMaxPagesEach(20)`. A page counts for the user who is signed in, and else for the
  address that its browser has come from, of IPv6 for the first 64 bits; a function of the application's says it otherwise. The address is what
  `RemoteHandshake.address` answers: `RemoteCdiHandshake` takes the request's, which is right behind a proxy too where the server knows it, and any
  other handshake has to say it. Without the setting there is no such limit, as before.
* **What a user has opened stays open when the page comes.** A `details` that somebody opened before there was a page, or while it was parked, was
  closed by the page's first message, since its tree says nothing of that. One whose `summary` the page itself hears a `click` of is still the page's:
  it opens once the page has done so, and not empty before.
* **What happens in an island wakes a parked page only where the page listens**: at the island, in it, or for such an event around it. Everything
  else in it is its program's, which needs no page. Of a page that has never lived the document says it, by Scala EE UI 1.5's `data-ui-hears`. The
  click that wakes a page after that counts, whatever was entered in an island's own fields.
* **A page that fails again and again comes to an end.** One that could not say what it remembers was asked again at once, and where the application
  shows its user the failure, which changes the page, that went round without an end. It is asked twice a second at the most now, and after ten
  failures in a row, with nothing done by its user, it ends with 4002: the browser shows it as it is, `data-ui-remote` is `over`, and asks for no other.
* **A page that comes and is gone at once is asked for less and less often**, up to every 15 seconds, as a server that does not answer. The browser
  began anew with every page that came about, four times a second.
* **In the test kit a link to a place on the page**, `#details`, leaves the page no more: the address changes, and Back leads from it.
* **It is built with Scala EE UI 1.5.0**, whose forms keep nothing of a field that they have refused.

## 0.10.1 (2026-12-24)

* **It is built with Scala EE UI 1.4.0**, whose router can leave the language out of the addresses, `RouterConfig(localeInPath = false)`. Nothing of
  Remote itself has changed: a new test follows such an address through clicks, Back and Forward, and through a page that is parked, made again or loaded anew.

## 0.10.0 (2026-12-23)

* **The earlier Remote is back as the base**: the code of `scala-ee-ui-remote` from Scala EE UI's repository as it was at
  `84badb7`, with its tests and its architecture. The first answer of a page is HTML with everything on it, and the
  browser's program, 15 KB with gzip instead of 33, takes that markup over node by node.
* **It stands on today's Scala EE UI**: a handler says with an `EventRule` what it wants and what the browser does at once, a list
  and an element ask for sizes with a `Watch`, the router has its `PageHistory`.
* **Sessions and signing out**: with `RemoteHandshake` at the endpoint a page knows the HTTP session and the user, `RemoteCaller`. It
  ends with the session, when somebody else signs in within it, and by `RemoteUi.end`; its browser loads the document again. A
  user who does something keeps the session alive.
* **`scala-ee-remote-cdi`**: `inject[T]` in a page, with a request context as long as the page and the context of the browser's session.
  `RemoteSettings.withScope` is the seam for it, and for other containers.
* **`scala-ee-remote-testkit`**: a page in a test, used as its user does it, with a server or without one.
* **Files**: `RemoteFiles.download` gives one to the browser from a handler, the field `fileUpload` takes them from the user, with their
  progress. Both go by HTTP, through the servlet `RemoteFiles` below the path of `RemoteSettings.withFiles`.
* **What was entered and not saved** is there again after a reload and after a restart: `RemoteSettings.withStates` has the browser keep it,
  encrypted by `EncryptedStates`, for the same user and a day. `remembered` does it for any value, and `scala-ee-remote-forms` for the forms
  over models: it tells whether somebody else has saved the record meanwhile. That one class is taken over from 0.9.0.
* **Islands**: `island` and `islandInput` of Scala EE UI 1.2, as they are. What happens in one is its program's first, its value goes to the page after
  a pause or with what the user does next, and it stays as it is when the server restarts.
* **Of a long text** the browser tells what is new in it, also of one that the page has given to the field, and a long message in parts. `RemoteSettings.longestText` is the limit, 4 million characters.
  A page whose browser told more than the WebSocket's 64 KiB lost its connection again and again before.
* **Typing goes to the server in steps**, every 300 milliseconds at the most, and before whatever the user does next. With the browser's receipts,
  which come along with the next event, that is about a quarter of the messages. A listener's `throttle` says otherwise.
* **Parked pages**: the server has a page only while somebody uses it. `RemoteClient.script` takes a `Waking`: a page for everybody comes alive with the
  first sign of its user, or when they want something of it, and gets what they had entered and clicked before. `RemoteUi.waking` chooses by who
  is there and how many. A page that nobody uses for a while is thrown away, `RemoteSettings.withParking` says after how long, and made again when
  its user is back. `RemoteUi.keepOpen()` keeps one running.
* **What a browser tells has a limit in every place.** A connection that has no page yet takes no more than one that asks for a page needs,
  and is closed after 30 seconds. A page remembers long texts of its fields alone. `RemoteSettings.withMostText` is how much all pages may have
  of them altogether, 64 million characters, not counting 65,536 for each.
* The browser's program is called `scala-ee-remote-<hash>.js`.
* **Columns and windows are dragged**, in the browser itself: a table's column by its edge and its header, a window by its bar, its edges and corners.
  Two clicks on the edge of a column fit it to its content. Windows are placed by the browser and stay in sight. The page hears where everything
  is in the end.
* **A click before the page is connected** is no longer lost: the page gets it when it is there, if it means the same there.
* A field that the user had changed took nothing from a page that was made again until that had been told as many events.
* `sample`, an application with a sign-in on a server of its own: `sbt sample/run`.
* It replaces everything that 0.9.0 has, whose interface is another one. Not there yet: `scala-ee-remote-ember`,
  `remoteView`, the plug-in with `remoteCheck`, the template, some limits and native images; the README has the list.
* It needs Scala EE UI 1.3, and must not be on one class path with `scala-ee-ui-remote`.

## 0.9.0 (2026-12-23)

The first version, a preview.

* `Remote.install` adds pages that run on the server to a servlet deployment: the document, the browser's part from this
  library's own JAR (33 KiB with gzip), and a WebSocket. The application needs no Scala.js.
* A page goes on after an interruption, with what the user has typed meanwhile, the focus and the cursor. It waits a minute for its
  browser, and ends with the window, with the login and with the deployment.
* `Remote.later` runs what asks a database or another service right after a handler, outside of its batch of changes.
* Tables scroll and load as in a browser. Columns and windows are dragged in the browser itself, without waiting for the
  server; a table over a database takes 100,000 rows and more; the keyboard, the editors in a table's cells and the lists of combo boxes work. A table without a height of its own, as on a phone, has the
  rows that the window shows.
* A page is built again after a restart, a new release, a reload or a longer absence, with what the user had entered in forms over
  models and in `remembered` values, the cursor and the scroll positions. The browser keeps that, encrypted with the application's secret
  (`setSecretFile`), without passwords. A record that somebody else has saved meanwhile is shown as it is, and the user decides.
* A page that is hidden for five minutes or that nobody uses for thirty ends on the server, and is back with the first touch;
  `Remote.keepOpen()` keeps one running. With too many tabs, the one that was not seen for the longest time goes.
* A page opens for who is signed in and holds a ticket of the document's; `setAnonymous(true)` opens it for everybody.
* Limits for pages, nodes, messages and what waits; a warning with the stack when a handler takes long.
* A page's router drives the browser's address, history, scrolling and head. Back is where the user was, scrolled as it was.
* A user who works stays signed in; one who does nothing is signed out as elsewhere. Signing out ends all pages.
* `scala-ee-remote-cdi`: `inject[T]` in a page, with the page's own request and the browser's session.
* `RemoteFiles.download` hands a file to the browser from a handler, `fileUpload` takes files from the user, both over HTTP.
* Islands: parts of a page that a program in the browser fills. `IslandCode` has the program and its style sheets, `RemoteSettings.addIslands` gives them
  out. A text of several megabytes goes in parts, and after that only what is new in it.
* `scala-ee-remote-ember`: `emberInput(_.text)` is Ember's document editor as a field of a form.
* `scala-ee-remote-testkit`: a page is used in a test as its user does it, without a browser, through a restart too, and with the deployment's
  sign-in, services and files.
* `sbt-scala-ee-remote`: `remoteCheck` finds calls into the browser and variables of an `object`, before `test`, `package` and `run`.
* The document goes out with a strict content security policy, and what a page says of an element's style works under it.
* The pages of a browser end when somebody else signs in within the same session.
* `scala-ee-remote-player`: `remoteView`, a component that shows a remote page within a page that runs in the browser, at an
  address of its own or following the application's router.
