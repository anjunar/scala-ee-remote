# Changelog

## 0.9.0 (not released)

The first version, a preview.

* `Remote.install` adds pages that run on the server to a servlet deployment: the document, the browser's part from this
  library's own JAR (19 KiB with gzip), and a WebSocket. The application needs no Scala.js.
* A page goes on after an interruption, with what the user has typed meanwhile, the focus and the cursor. It waits a minute for its
  browser, and ends with the window, with the login and with the deployment.
* A page opens for who is signed in and holds a ticket of the document's; `setAnonymous(true)` opens it for everybody.
* Limits for pages, nodes, messages and what waits; a warning with the stack when a handler takes long.
* `scala-ee-remote-player`: `remoteView`, a component that shows a remote page within a page that runs in the browser.
