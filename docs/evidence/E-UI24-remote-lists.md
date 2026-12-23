# E-UI24 — 1.2: the virtual lists in Scala EE UI Remote

Kind: experiment and build, 2026-12-22. ARCHITECTURE 16.8, ADR-UI21. The request: the owner's of 2026-12-22, on hearing that
virtual lists do not work in Remote: "do that, it should work".

Setup: Linux, 4 processors, 16 GB, OpenJDK 25.0.5, Node.js 26.8.0, Chrome 159, sbt 2.1.2, Scala 3.9.0, Scala.js 1.23.0.

## 1. The suites

`npm/browser-tests/test/lists.spec.mjs`, 45 tests in Chrome with the browser's program as it is:

* 19 tests of the three lists, each run twice: with the list in the page itself, and on a server 20 ms away. They ask what a
  user sees in the frame: which rows, edge to edge, up to both ends. Rows of different heights, a header, paging, loading,
  the position after a reload, columns of a grid, 100,000 rows, a header that goes along sideways, sorting, selection by
  click and by key, editing text, a box and a choice, the width and the order of columns by key, the menu of the columns, a
  combo box in a cell, Tab.
* 7 tests of what only a distance has: 150 ms away the next rows are there before the server knows that they are wanted; 40
  scroll steps are fewer than 15 messages; what the server scrolls is not told again; a list that is scrolled without a
  connection; a table and a loading table after a restart of the server; what a jump sends.

The tests of the lists in the page were begun against the controls as they were before anything was changed, so they say
that a local page works as it did. The faults they found are in section 3.

`RemoteListsSpec` in `remote/src/test`, 9 tests on the JVM and on Node.js: the protocol of sizes and positions without a
browser, and what a browser that tells nonsense gets.

Everything that was there before passes as well: the 44 tests of `remote`, the suites of ssr, router, viewport, controls,
forms, rest, cdi and webauthn on the JVM and on Node.js, `tier0Check`, `tier1Check`, `markupCheck`, `scanCheck`,
`rulesCheck`, `sampleCheck`, `siteCheck`, all 106 tests of `npm/browser-tests` in Chrome, and
`scripts/verify-compatibility.sh --use-published` against 1.0.0, 1.1.0 and 1.1.1.

## 2. A table over a database

The template's tasks on Remote with one page more: a `tableView` of three columns over all tasks, 100,000 of them in SQLite,
read by a `RemoteListProperty` with `offset`, `limit` and a count. A frame of 448 pixels shows 14 rows. Chrome on the same
machine, over a real WebSocket.

| | Rows shown after |
|---|---:|
| Row 50,000 | 187 ms |
| Row 99,900 | 119 ms |
| Sorted by title, descending | 135 ms |
| 40 turns of the wheel by 120 pixels, one every 25 ms | never an empty frame |

After a restart of the server the table was where it had been, with the order of a new page: without `crawlable` nobody keeps
that.

| 200 pages with this table (`load` without a browser) | |
|---|---:|
| Heap per page after it opened | 1.7 MB |
| Heap per page after a jump into the middle, 55 rows | 2.8 MB |
| All 200 jump at once, and all have their rows after | 2.0 s |

A row of three cells is some 50 KB. A histogram of the heap shows where it is: about 76 of Property's holders per row, the
widths, positions and states that a row and its cells bind.

*What goes over the line:* 80 KB of JSON for the 50 rows of a jump, and as much before it for the rows that say that they are
loading. It is the same few words over and over, 2.5 KB with gzip. Scala EE WebSocket does not negotiate
`permessage-deflate`, which would bring it down to that.

The program for the browser: 20.2 KB, 7.9 KB with gzip, 7.0 KB with Brotli (E-UI23: 17.3, 6.6, 5.9).

## 3. Found on the way

* **The first click into a scrolled table selected nothing**, in a local page as well, and in the published 1.1: the mouse
  button gives the table the focus, the table scrolls to its focused row, which is the first, and the button comes up over
  another row. A table now follows a focus that is to be shown (`:focus-visible`), which a click's is not.
* **The menu of the columns opened without the focus**, in a local page as well: its entries are made after the handler that
  opens it. It takes the focus with the next picture.
* **A combo box's table was beside its drop-down and not in it**, in a local page, on `master` since E-UI23 and in no
  release: the table was moved into a method whose given parent was the overlay.
* A page that is made again after a restart knew nothing of sizes and positions: the browser's program took the elements for
  watched, because the page before had them watched. And a table that hides its frame while it knows no rows has no position
  to tell until it shows it. The program now forgets what the old page knew, and tells the position with the size.
* On Node.js what follows a size comes a message later than on the JVM, so a test has to wait for it.

## 4. Not covered

A finger on a real phone, whose scrolling goes on after it has left the glass. A proxy between browser and server. The width
of a column by its content and dragging, which Remote does not have.

## 5. Firefox and WebKit

They were not installed where sections 1 to 3 were run. CI ran them, and 6 of the 318 tests of `npm/browser-tests` failed;
then all of them ran in Playwright's image 1.63.0 (Firefox, WebKit 26). The cause was in the tests
each time, not in the library:

* The connection in memory kept no order: WebKit may fire two timers for the same moment the wrong way round, so the browser's
  program got messages out of turn. A WebSocket does not do that. The program noticed, and had the page made again.
  The connection keeps the order now.
* Firefox scrolls by no more than a page for one turn of the wheel, and WebKit in several steps, which a test has to
  wait for.
* Firefox gives a distance as 4.00003 pixels.

Seen in WebKit, in a local page as in Remote: where a list corrects its place because a row above turned out higher, the
browser ends the turn of the wheel there. What is seen stays in its place, the wheel gets less far. Nothing is done about it.

318 of 318 tests pass in Chromium, Firefox and WebKit.

## 6. To repeat it

`sbt "remote/testOnly *RemoteListsSpec; remoteJS/testOnly *RemoteListsSpec; browser-testsJS/fastLinkJS"`, then
`npm test -- lists.spec.mjs` in `npm/browser-tests`.
