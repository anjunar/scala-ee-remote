# E-R9 — A table over a database of 100,000 rows

Kind: experiment, 2026-12-23. ARCHITECTURE 8.4. The owner's question before the first release: does a page on a server take lists of more
than 100,000 entries?

Setup: as in E-R3, the server with `-Xmx2g`, SQLite 3.54 as a file; Scala EE UI as in its 1.2.0.

`remote-tests` `TestTasks`, `/open/tasks`: a `tableView` of three columns over a `RemoteListProperty`, whose loader asks the database in the
page's own turn, with `limit`, `offset`, an order and a count. `npm/browser-tests/tasks.mjs <rows> <browser> <milliseconds>` measures: in a
browser until the 15 rows that a frame of 486 pixels shows are there, and with 200 pages that say what that browser has said.

## 1. What a user waits for

| Chromium, 100,000 rows | on one machine | 40 ms there and back | 100 ms |
|---|---:|---:|---:|
| to the middle | 60 ms | 104 ms | 214 ms |
| to the end | 45 ms | 82 ms | 143 ms |
| sorted the other way round | 51 ms | 66 ms | 139 ms |
| the scroll bar put anywhere, 30 times: median, longest | 65, 115 ms | 100, 130 ms | 165, 216 ms |

WebKit and Firefox at 40 ms: 90 to 145 ms for each of the first three, and 99 to 150 ms for the scroll bar.

The first run showed something else: the edge of the table was empty while the wheel turned. The page has the rows of one screen more on
either side since then (Scala EE UI, E-UI30, 6).

| Frames with a gap, 40 turns of the wheel by 120 pixels | in 4 s | in 2 s | in 1 s |
|---|---:|---:|---:|
| 40 ms, Chromium: before, now | 0, 0 of 240 | 55, 0 of 121 | 54, 2 of 62 |
| 100 ms, Chromium: before, now | 118, 0 of 240 | 112, 2 of 121 | 56, 43 of 62 |

## 2. What it costs the server

| 200 pages with this table | before | now |
|---|---:|---:|
| memory of the heap for a page that has opened | 420 KiB | 565 KiB |
| after a jump into the middle | 532 KiB | 838 KiB |
| all 200 jump at once, until the last has its rows | 0.2 to 0.4 s | 0.2 s |

37 KB of JSON opened the page, and 39 came with a jump. It is 58 and 80 KB now; the connection does not compress.

## 3. A million rows

| 40 ms | Chromium | Firefox |
|---|---:|---:|
| to the middle, to the end | 118, 111 ms | the wrong rows |
| the scroll bar anywhere, median | 249 ms, most of it SQLite's way to the offset | |
| memory for a page | 562 KiB, 834 after a jump | |

**The limit is the browser's.** The rows that are not there are empty space, and a browser makes nothing higher than a certain number of pixels,
measured with an empty element: Firefox 17,895,627, which is 559,000 rows of 32 pixels, Chromium and WebKit 33,554,428, which is a little more
than a million. Who has more lets the
user search, or pages (`paging = true`).

An `offset` lets a database count its way through the index: 0.2 s at half a million rows here. The table asks for places, so a loader cannot do better by
the last key it has seen.
