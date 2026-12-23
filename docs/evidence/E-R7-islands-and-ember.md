# E-R7 — Islands, and Ember as the first

Kind: experiment and build, 2026-12-22 and 2026-12-23. Package R7 of the plan. Its done: a page on a server edits a document in Ember and
stores it. What an island is, is Scala EE UI's (its ARCHITECTURE 16.8 and E-UI29); here is the whole way, with a server that gives the
programs out, a network and three browsers.

Setup: as in E-R5, with Scala EE UI Ember 3.7.0 from Maven Central. `TestDocuments` has the page with the editor, `TestIslands` one with an island written by hand
in plain JavaScript. Other builds ran on the machine.

## 1. The package's done

| | Shown by | Result |
|---|---|---|
| A document is written in Ember and stored | "a document is written in Ember, and the page saves it" | words in bold; the server reads the document, stores it and shows its HTML; loaded again it is the same |
| The page says how the editor is | "the page says how the editor is, and the text stays" | language, colours, locked, emptied; another language is another editor with the same text and the cursor where it was |
| | "pages and the whole ribbon" | a sheet of paper, the ribbon with its tabs, in German |
| Pictures | "a picture goes to the application, and the document has its address" | the bytes and the name arrive, umlaut included; the document has the address |
| A document of another kind | "what is no document is not shown, and stays as it is" | in its place a sentence; the server refuses to store it |
| A restart | "a document survives a restart, with what was written meanwhile", with the one line and with pages | laid out as before; what was typed without a server is there; the user goes on writing where they were |
| Within an application of the browser's | "in a page of the browser's own" | the same as a route of that application |

And beside them, with the island written by hand: its program comes once and its styles before it is filled; a million characters over a line with 200 ms;
a text that is too long; a text of 700,000 characters that nobody can pack, which survives a restart by the display alone, and of which the
player says after a reload that it is not there.

## 2. The numbers

| | Budget | Measured |
|---|---|---|
| B-R1, the player | 60 KiB with gzip | 32.4 KiB; 31.6 before this package |
| the editor's program | none | 736 KiB with gzip, 2.6 MiB without; its style sheets 7.5 KiB |
| until the editor is there, on the same machine | none | 0.6 s with an empty cache, 0.05 to 0.08 s after that |
| the first sentence in a new document | | 26 KB, once: a new document has 23 KB of Word's styles |
| each sentence after that | | one message of 68 bytes for 26 characters |
| the server's end | | 73 unit tests |
| in the browser | | 72 tests, 216 runs |

## 3. What was decided on the way

- **An island is a custom element with a text for a value.** The browser joins an element and its program in whichever order they come. Nothing of
  the application's classes goes into the browser.
- **The program is a file that the application names.** A page with an island that nobody gives out ends, and the log says what to add.
- **Long messages go in parts, each of them answered**, and a change of a long text is only what is new in it. The first was a
  need: 512 KiB were the end of a message, and a picture in a document is more.
- **What is too long is not sent.** The page ends with a sentence that says so, and everything stays on the screen to be copied. A field that quietly keeps less than the user
  sees would be worse.
- **The editor is a module of its own**, `scala-ee-remote-ember`, with its program in the JAR. The player does not know it.
- **Protocol 4, connection 3.** The player and the server come from one JAR, so nobody has to do anything.

## 4. What the tests found

- **The cursor jumped to the beginning.** After a restart the document was complete and had the focus, and the next letter stood before the first word: an editor
  that begins anew has no cursor, and a browser puts one at the start. An island can say now what its user sees besides the value
  (`IslandElement.view`), and the next display gets it.
- **A `StringBuilder` took three arguments as one.** `append(text, from, to)` of Scala's builds a tuple and writes that down. The server's is Java's.
- **A list lost its place, now and then, in one test of R4.** Whoever went back to it and on again before the browser had told of its scrolling found it at the top
  the next time: in between, the place of a page that was not all there yet was kept as the user's. Now the place that is looked for stays until it is reached. The new test
  "who goes back and at once forward again finds the list as it was" failed every time in Chromium before.
- **A cut between two halves of a character.** The parts of a message are not divided there: a WebSocket's text could not carry them.

## 5. What is not in it

- The history of changes after a restart: undo begins anew.
- Two users in one document at the same time. Who saves last is told so by the record's version.
- `imageCropper` as an island. It works in a page of the browser's own; a page on a server takes a picture with `fileUpload`.
- A policy of `style-src 'self'`: Ember writes some of its styles into the document. That belongs to the security review (R8).

## 6. Not covered

- What E-R6 lists: a native image, the load test, Safari and phones, a finger. The module names its files for a native image; nobody has built one with it.
- Ember's Word functions one by one: they are tested where they are made.
