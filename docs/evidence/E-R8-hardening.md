# E-R8 — Tests without a browser, the build's check, security, load, native image, phones

Kind: experiment and build, 2026-12-23. Package R8 of the plan. Its done: a page can be used in a test without a browser; the security review has no open
finding; after a change of the code the half-filled form is there again. What Scala EE UI has of it is its E-UI30.

Setup: as in E-R5. An i7-14700KF (8 P-cores, 12 E-cores) with 32 GB, Windows 11, GraalVM 25.3.4.1. Other builds ran on the machine.

## 1. The package's done

| | Shown by | Result |
|---|---|---|
| A page in a test without a browser | `TestKitSuite` (13) | fields, buttons, links and tables by what a user reads; a restart, an interruption, a release; files both ways; sign-in and logout; services of CDI; the editor Ember by its value |
| | the template's `CounterSuite` | the same for somebody who begins |
| The review has no open finding | section 2 | eight findings, each closed and with a test |
| The form is there again after a change | `dev.mjs` | the template under `sbt dev`, with a form of its own: a name is typed, the source is changed, the page shows the change with the name in it; a finding of `remoteCheck` stands over the page |
| Code that cannot run on a server is found | `sbtScalaEeRemote/testFull` (4), `remoteTests/remoteCheck` | calls into the browser, what comes too late, variables of an `object`. The pages of the first real application were read with it and have none |

## 2. The security review

What the reviewer took for granted: a stranger speaks the protocol as they like, has a session or none, and may be a user of the application who wants more than theirs. Read
were the ways in (document, `hello`, events, state, files, addresses), what belongs to whom, and what a page can be made to cost.

| | What was possible | Now | Shown by |
|---|---|---|---|
| 1 | The document had no content security policy, and a strict one of the application's own would have refused the pages' styles: a text that somebody brings in as markup would have run as a script | a strict one by itself; styles set by their own interface | all browser tests: they fail when a browser refuses anything |
| 2 | Somebody signs in with the session of somebody else without a logout: the pages of the first stayed open, in other tabs too | they end with the next request of the second | `RemoteSuite`, `TestKitSuite` |
| 3 | A browser says that its window is a billion pixels wide, and a grid makes as many columns | 16 384 by 8192 at most | `RemoteScrollingSpec` (UI) |
| 4 | Each field of a page filled with 4 million characters | one limit for all of them together | `RemoteIslandSpec` (UI) |
| 5 | Any number of empty files, which weigh nothing for the limit of bytes and something for the server | 1000 for a page | `FilesSuite` |
| 6 | One export asked for a hundred times at once: each runs the application's function | one at a time, the others get 409 | `FilesSuite` |
| 7 | An address with a line separator in it, which a log takes for a line of its own | percent-encoded | `NavigationSpec` (UI) |
| 8 | A handler that hangs was named in the log only if a click had started it, not a timer or an answer | whoever has the turn is seen | `TurnDispatcherSpec` (UI) |

**Looked at and right already**: a page's name does not open it for anybody but its owner; tickets are good once and for one user, one session and one address; the state in the browser is
encrypted and bound to user, address and secret; an event for what is not there, not to be clicked or of the wrong kind does nothing; the origin of a WebSocket
is checked; files have names that nobody guesses, and `Content-Disposition` for what the user has brought.

**Taken as it is**, and written down (ARCHITECTURE 7.2, 7.3; README):

- Who comes without a session, which only `anonymous` allows, is held by the number of all pages and not by one of their own.
- A page keeps the rights it was opened with until an action asks again. So each action has to ask.
- A logout that keeps the session has to say `RemotePages.end(session)`.

## 3. Load

`load/run.ps1`: the server on four P-cores (8 threads) with 2 GiB, the users on the E-cores of the same machine, over real WebSockets. A user searches
among 1000 people, letter by letter, opens one, changes the name and saves; every 0.6 seconds one event on average.

| Run | Result |
|---|---|
| `work 1000 30` | 65 616 events, 1595 a second; median 0.2 ms, 90 % 0.5, 99 % 1.9, 99.9 % 16.1, the last 29.7; 0.43 processors; 267 µs an event; 1069 characters to the browser; 1.05 % of the time collecting; opened 5720 a second, 156 KiB each |
| `work 5000 30` | 326 098 events, 7866 a second; median 0.3 ms, 90 % 0.7, 99 % 43.9, 99.9 % 69.3, the last 93.4; 1.49 processors; 190 µs an event; 4.64 % of the time collecting; 155 KiB each |
| `flood 1000 15` | one browser sends without a pause: 4633 messages in 20 s. The 1000 others: median 0.2 ms before and during it, 99 % 1.7 before, 2.2 during it, 99.9 % 12.0 and 18.0 |
| `back 2000` | the server lets all connections go at once: 2000 of 2000 have their page back, the median after 420 ms, the last after 620 ms; 175 attempts were refused by the system and repeated |
| `churn 10000 64` | 10 000 pages opened, used and closed, 2000 to 2200 a second: 0.1 MiB more in use than before, 22 threads |

`flood`, `back` and `churn` ran with the corrected Servlet (below).

**What the test found.** The first runs left memory behind: 70 MiB after 1000 users, 360 after 5000. A histogram named `RequestContextController`: who asks a CDI container
for one gets a dependent instance, and the container keeps it until it ends. That was in three places: Scala EE Servlet's CDI bridge, for each HTTP request, since 1.0.0;
`RemoteCdi`, for each page; and `RootScope` of Scala EE UI, for each server render. With the Servlet of Maven Central 50 000 requests leave 35 MiB, with
the corrected one nothing. The correction is a commit in a clone of its own (`request-controllers`, `014b987`) and needs Servlet 1.1.1 or 1.2.

## 4. As a native image

`npm/browser-tests/native.mjs` builds the test server: CDI, forms with their description, tables, files, the editor Ember. 54 to 62 s, 63 MiB, at most 6.1 GiB of memory for the build.

- **The first build ran and stopped at once**: the program of the test's own island was not in it. The modules name their files in
  `META-INF/native-image`; an application has to do it for its own. The message says so now.
- **76 of 76 browser tests pass against it in Chromium**, those with a server that is stopped and started among them, and Ember's.
- `load/run.ps1 -Native work 1000 15`, and the same on the JVM right after it, both with 2 GiB:

| | Native image | JVM |
|---|---|---|
| Listens after | 0.11 s | 0.72 s |
| The machine's memory, at the start / at most | 31 / 417 MiB | 216 / 891 MiB |
| Memory for a page | 145 KiB | 155 KiB |
| The answer, median / 90 % / 99 % / the last | 0.3 / 2.4 / 84 / 240 ms | 0.3 / 1.0 / 12 / 51 ms |
| Processors | 0.39 | 0.50 |
| Of the time collecting | 9.0 % | 0.8 % |

The serial collector stops everything. `--gc=G1` ends the build on this machine, although the build itself recommends it: `g1GCStructs.h not found`. Nothing was built under Linux.

## 5. Phones

`phones.spec.mjs`, with a line of 100 ms there and back: a Pixel 7 in Chromium, an iPhone 15 in WebKit, both as Playwright has them. A form with the notice of an interruption;
windows and the lists of combo boxes, upright and turned; a table that scrolls; and in Chromium, where a test can move a finger as the system does, a window
and a column that are dragged and a page that scrolls beside them.

It found one: **a window did not follow a finger.** The browser took it for one that scrolls. Scala EE UI's window says `touch-action: none` for
its header and handles now. How wide a window may be on a phone is the style sheet's: `max-width: calc(100vw - 16px)`.

## 6. What was decided on the way

- **The test kit plays the real batches** on nodes of its own, with the player's code. A second reading of the page's tree would test
  something that no browser does.
- **`remoteCheck` reads class files**, not sources: it sees what the compiler made, inlined and imported, and needs no plug-in of the compiler.
- **`sbt dev` is Scala EE Dev's.** Remote needed nothing of its own for it, since a page survives a restart anyway.
- **Two servers with one secret** need no more than a proxy that keeps a browser with one of them. A page of one server is built again by another:
  "a server that stops gives each page its state first" (`ResumeSuite`) does it with two that run at the same time.

## 7. The checks

| Check | Result |
|---|---|
| `remoteTests/testFull`, `sbtScalaEeRemote/testFull` | 91 passed |
| `remoteTests/remoteCheck`, `reflectionCheck` | passed |
| `playerCheck`, B-R1 | 32.6 KiB with gzip of 60; the editor 736.0 KiB |
| `npm/browser-tests` | 225 passed: Chromium 77, WebKit 75, Firefox 73. The others are phones that Firefox cannot be, and a finger that WebKit does not have |
| the same against the native image | 76 of 76 in Chromium; the 77th, on a viewport without a position, came after it |
| `template.mjs`, `dev.mjs` | passed |

## 8. After the first use

The first application took R8 the same night, and two things came back:

- **`remoteCheck` took a `val` for a variable** when an object has it from a trait (`object Access extends PolicyDsl[…]`). Scala writes it into a field that
  is not final, through a setter of the trait's, `…$_setter_$everyone_$eq`, where a `var` has `everyone_$eq`. The check tells the two apart now, and a
  reactive value or a collection from a trait is still found (`RemoteScanSuite`).
- **A table as high as its rows was empty after 8192 pixels.** It has the rows that the window shows now (E-UI30, 5, in Scala EE UI), and is where it was
  after a restart. The player has 33.2 KiB for it, and the page's protocol is 5.

After that: 234 browser tests passed, Chromium 80, WebKit 78 and Firefox 76 of 80 each and the others not for them, with the tests of the server and of the plug-in. Not again: the
load run and the native image.

## 9. Not covered

- A phone in somebody's hand, and Safari itself.
- A finger in WebKit: Playwright cannot move one there.
- The deadlines of 5 and 30 minutes, which run as seconds in the tests.
- A load test on a server like the one in production, or over a real network.
