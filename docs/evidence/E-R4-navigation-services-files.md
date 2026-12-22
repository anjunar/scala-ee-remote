# E-R4 — Addresses, services and files

Kind: experiment and build, 2026-12-22. ARCHITECTURE 4.1, 4.2, 6.5, 6.6, 7.2, 7.4 and 7.5. Package R4 of the plan. Its done: an
application with a sign-in, a list and a form runs all on the server; Back and Forward are right, also within an application
of the browser's that has its own router; who only types stays signed in for longer than the session lasts, and who does
nothing does not; signing out ends all pages of the user.

Setup: as in E-R3. Scala EE Servlet, WebSocket and CDI 1.1.0, Scala EE UI 1.3.0-SNAPSHOT (E-UI26). Other builds ran on the
machine.

## 1. The package's done

| | Shown by | Result |
|---|---|---|
| All on the server | `shop.spec.mjs` with `Shop`: a sign-in over HTTP, a list from an application-scoped bean, a form with the rules of Scala EE Validation, a call through a contract in the user's name | runs in three browsers; the application has no Scala.js |
| Back and Forward | `routes.spec.mjs` (12), in the window and within `Shell`, an application of the browser's with a router | address, page, title and scroll position are those of the entry, also after loading the document again, and also where the list comes 150 ms after its page |
| Signed in | `session.spec.mjs`, a session of three seconds | who types is signed in after more than twice that; a page that changes by itself, with nobody at it, ends with the session |
| Signing out | `shop.spec.mjs`, two windows | both say that nobody is signed in any more, and loading again leads to the sign-in |

## 2. Files

`FilesSuite` (4) and `files.spec.mjs` (3): a file goes to the page's owner once, and to another user, another browser of the
same user or nobody it does not; names with umlauts, with directories, and with a character that turns the text; one that
cannot be written; two files in their order with their hashes; too large, not wanted, too much, broken off, and not reaching
the server, each with what the page is told; and nothing left in the directory when the field, the page or the server is gone.

## 3. The numbers

| | Budget | Measured |
|---|---|---|
| B-R1, the player | 60 KiB with gzip | 22.3 KiB; 19.0 before this package |
| the server's end | | 35 unit tests |
| in the browser | | 32 tests, 96 runs |

In between the player had 28.9 KiB: `"a b".split(" ")` in Scala.js brings the engine for regular expressions. The browser's
own `split` does not.

## 4. What is easy to get wrong

- **A second click on "done"** before the browser has gone back would be a second way back, out of the list. The way back
  takes one at a time, and a test clicks twice.
- **A list that comes after its page** leaves the page too short to scroll to where it was. The player tries again with each
  change.
- **Playwright's WebKit** on Windows reads only the plain file name of `Content-Disposition` and shows `M_rz` for `März`,
  which the test allows it. Safari itself was not tried.

## 5. Not covered

- What E-R3 lists: a native image, the load test, page timers for `busyWarning`, Safari and phones.
- Windows of `Viewport` on a remote page open, hold a form and close (one test). They are not centred, moved or resized: that
  needs measures from the browser (R6).
- An upload that goes on while the page has lost its WebSocket for longer than the grace period is lost with the page (R5).
- An address with a file is asked for by the browser's own means, and what a download manager makes of an address that works
  once was not tried.

## 6. How to repeat it

```
sbt remoteTests/testFull
sbt "playerCheck; reflectionCheck"
sbt "remoteTests/testServerClasspath; playerTests/fastLinkJS"
cd npm/browser-tests && npx playwright test          # EMBER_FIREFOX_CHANNEL=moz-firefox where Playwright's build does not start
sbt publishAllLocal, then in npm/browser-tests: node template.mjs
```
