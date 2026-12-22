# E-R3 — The runtime on the server and the finished player

Kind: experiment and build, 2026-12-22. ARCHITECTURE 4 to 7. Package R3 of the plan. Its done: the counter runs without
Scala.js in the application's build; a connection that is cut and comes back brings the page back, with the focus and the cursor
where they were; a duplicated tab is a page of its own, and a page from the browser's cache connects again; invented and broken
messages change nothing outside the rules; B-R5 holds in Chromium, Firefox and WebKit.

Setup: Windows 11, Oracle GraalVM 25, Node.js 26.4.0, sbt 2.1.2, Scala 3.9.0, Scala.js 1.23.0; Chromium (its own headless
mode, with the cache for the way back), Firefox (the installed one, over BiDi) and WebKit as Playwright 1.63 drives them.
Other builds ran on the machine, so times are what a busy computer gives.

## 1. The package's done

| | Shown by | Result |
|---|---|---|
| The counter without Scala.js | `node template.mjs`: a copy of `template/`, `sbt run`, three clicks in Chromium | runs; its build has no plugin |
| Cut and come back | The connection is cut for more than a second, text is typed in the middle of a field meanwhile | the field is the same element, has the focus and all the text, the cursor is behind what was typed, and the server has the text |
| A second tab | A window opened by the page, which gets a copy of its session storage as a duplicate does | two counters |
| The browser's cache | Chromium keeps the page: away, back, a click | the same page with its state. Firefox and WebKit loaded it again here, as these builds do not keep it; what they would do is tested by hand-made `pagehide` and `pageshow` in all three |
| Invented and broken messages | `RemoteSuite`: eight first words that are none, eight kinds of wrong tickets and versions, nine addresses, six window sizes, eight messages of a page that cannot be, a batch that never was, 600,000 characters | each ends its own connection or page; a page beside them goes on |
| B-R5 | 45 characters at 15 ms each over 300 ms there and back; a click | nothing lost, in the field and on the server; the click shows after 100 to 115 ms |

## 2. The budgets

| | Budget | Measured |
|---|---|---|
| B-R1, the player | 60 KiB with gzip | 19.0 KiB; 35.6 KiB without the Closure compiler |
| B-R4, back within the grace period | usable after 300 ms | from the break to the answer of a click that was made in that moment, five times each, without added latency: Chromium 7 to 120 ms, WebKit 102 to 119 ms, **Firefox 215 to 384 ms** |
| B-R5 | above | |

**Firefox misses B-R4 by up to 84 ms, and that is its own pause**: it waits 200 to 400 ms before it opens a WebSocket to a
server where one has just broken. With its setting `network.websocket.delay-failed-reconnects` off it took 42 to 178 ms. The
pause protects servers, so the player leaves it alone. The user can type and click meanwhile.

## 3. The server's end

`RemoteSuite` and `DeploymentSuite`, 27 tests with a client of Java's own over real sockets: the document and its files, going
on over another connection with an answer that was lost, a second connection that takes over, the grace period, `bye`, a ping
while a handler sleeps for three seconds and the warning with its stack, a handler that fails, a page that cannot be built,
nobody signed in, another user and another browser with the page's name, a session that ends, another origin, the limits, own
endpoints beside it, a context path, the wrong order of installing, a deployment that stops.

**Reading the code again found a fault that no test had**: a connection that broke between its `hello` and the page's first turn
left a page behind that nobody came for. The test for it opens and cuts a hundred; without the fix it fails.

## 4. In the browser

13 tests of the player with a network between it and the server that a test cuts, delays or silences, and one of `RemoteView`, in
three browsers. Besides those above: what a page does while its browser is away, a payment that goes out once for three clicks,
a handler that fails, coming back too late, a login that ends while the page is open and while it is away, a server that starts
again, a network that says nothing.

## 5. Not covered

- A GraalVM native image. The metadata for the player's files is there and has not been tried.
- Memory and many pages at once: the load test is R8's. B-R3 was measured in R0.
- A page's own timers do not count for `busyWarning`; only what its browser asks for does.
- Safari itself, and phones.

## 6. How to repeat it

```
sbt remoteTests/test
sbt "playerCheck; reflectionCheck"
sbt "remoteTests/testServerClasspath; playerTests/fastLinkJS"
cd npm/browser-tests && npx playwright test          # EMBER_FIREFOX_CHANNEL=moz-firefox where Playwright's build does not start
sbt publishAllLocal, then in npm/browser-tests: node template.mjs
```
