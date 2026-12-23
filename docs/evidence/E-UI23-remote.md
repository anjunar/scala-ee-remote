# E-UI23 — 1.2: Scala EE UI Remote

Kind: experiment and build, 2026-12-22. ARCHITECTURE 16, ADR-UI20. The request: the owner's roadmap of 2026-12-22, phase 3,
"Scala EE UI Remote", done "when the surface runs on the server and the browser only shows it".

Setup: Linux, 4 processors, 16 GB, OpenJDK 25.0.5, GraalVM CE 25.0.1, Node.js 26.8.0, Chrome 159, sbt 2.1.2, Scala 3.9.0,
Scala.js 1.23.0.

## 1. The suites

`remote/src/test`, 44 tests on the JVM and on Node.js:

* `RemoteTreeSpec`: what a browser gets of a change. `Mirror` keeps what the messages say, as the browser's program does, and
  is compared with the tree. One test does it for 300 random histories of inserts, moves, removals and writes, with one to
  several changes in a turn.
* `RemotePageSpec`: events in order and once, values before handlers, a connection lost at every point and resumed, a page
  that is given to its caller only, a slow browser, the limits, the end of a page with what it owns, `later`.
* `RemoteTier1Spec`: Tier 1 over what the browser has been told, 99 checks, the same as the string backend's.
* `RemoteApplicationSpec`: a document with router, head, forms and a combo box.

`npm/browser-tests/test/remote.spec.mjs`, 20 tests in Chrome with the browser's program as it is: markup taken over node by
node, focus, caret and typing kept while the page answers slowly, keys, links, Back and Forward with the scroll position, an
overlay at its box, connections that break all the time, a server that knows the page no more, what is typed before the
connection is there.

Everything that was there before passes as well: the suites of ssr, router, viewport, controls, forms, rest, cdi and webauthn
on the JVM and on Node.js, `tier0Check`, `tier1Check`, `markupCheck`, `scanCheck`, `sampleCheck`, `siteCheck`, `rulesCheck`,
all 61 tests of `npm/browser-tests` in Chrome, and `scripts/verify-compatibility.sh --use-published` against 1.0.0, 1.1.0 and
1.1.1.

## 2. An application

The template's tasks (`scala-ee.g8`) on Remote: one JVM project of nine files, an SQLite database, a list with a form and a
form per task. `sbt dev` compiles a change to a page, starts the server again and shows it after 2 to 6 s. No Scala.js, no REST contract, no JSON mapper; the template's own version has three modules. The start page
follows `database.live`.

Two Chrome windows at one server (`check.mjs`): added in one, seen in the other after 9 to 42 ms and in the first after 3 to
11 ms; ticked, unticked and deleted likewise; a stale save is told as such; Back; 404 for a task that is not there. A
session of all this was 22 messages, 5.2 KB to the window and 0.8 KB from it. The server was stopped and started again while
a note was typed: the page was back by itself, with the note and its focus, and could be saved.

As a GraalVM native image: built in 1:44 minutes without a line of configuration, 45 MB, 60 MB of memory with the two
windows, the same walk passed.

## 3. What a page costs

`load.mjs` opens pages over WebSockets without a browser, on the same machine; heap after a full collection.

| Rows in the list | Pages | Opened in | First message | Heap per page | A change is shown by all after |
|---:|---:|---:|---:|---:|---:|
| 0 | 2,000 | 2.7 s | 1 KB | 92 KB | 197 to 735 ms |
| 20 | 2,000 | 4.6 s | 6 KB | 284 KB | 311 to 440 ms |
| 200 | 500 | 3.7 s | 54 KB | 1,997 KB | 279 to 359 ms |

A row (a box bound to its task, a link, texts) is 9.5 KB, most of it the holders of its form control. It was 12 KB before the
elements of a server render kept their attributes in `FewEntries` instead of a `LinkedHashMap` each, which every server
render gains from as well.

The program for the browser: 17.3 KB, 6.6 KB with gzip, 5.9 KB with Brotli.

## 4. Found on the way

* A `Property` that several pages were given failed with "off the UI thread", as it should: a page's holders are its own.
* Scala EE ORM refuses to load in a batch, and every handler and every continuation of a page's future is in one. Hence
  `RemoteUi.later`, and a pool of its own for a route's loader.
* The router's fallback hid the reason of a failed load from everybody. It goes to the page's error handler now.
* The macro behind `Pages.routes` read a trait's methods in an order that differs between two compilations. It sorts them by
  their position now.

* An event told between the connection and the page's answer was taken for the next one, and those that waited to be told
  again were dropped as done. The test that breaks connections all the time found it, in one of three runs once the machine
  was busy. The browser now tells nothing before the page has answered, and the page accepts the next number only: with a gap
  it ends the connection, and the browser tells all again. 60 runs of the four tests with losses have passed since.

## 5. Not covered

A proxy between browser and server. Real networks: the losses were made by a test's pipe and by stopping the server. More
than 2,000 pages. Firefox and WebKit were not installed here; they came later the same day (E-UI24, section 5).

## 6. To repeat it

`sbt "remote/test; remoteJS/test; browser-testsJS/fastLinkJS"`, then `npm test` in `npm/browser-tests`.
