# E-R6 — Tables, windows and gestures

Kind: experiment and build, 2026-12-22. Package R6 of the plan. Its done: a table scrolls on a page on a server and loads what is
seen; a column is dragged without a jerk at 100 ms of latency; a window can be moved. The code is Scala EE UI's (its ARCHITECTURE
16.7 and E-UI28); here is the whole way, with a server, a network and three browsers.

Setup: as in E-R5. `TestTables` has the pages, `network.mjs` the network: 100 ms there and back. Other builds ran on the
machine.

## 1. The package's done

| | Shown by | Result |
|---|---|---|
| A table scrolls and loads | "a table of 5000 rows scrolls, and asks for what is seen" | five jumps through the list, the last to its end; every place is full of rows, of the right ones, and the browser never has more than a few dozen |
| | "the wheel, and the header goes with the columns" | twelve turns of the wheel; the header is above its cells in the same frame |
| | "rows of their own heights stay where they are while others come" | fourteen steps down and up through rows of one to six lines: a row that is seen before and after a step is where the user scrolled it to, within 2 pixels; in WebKit too, which has no scroll anchoring |
| A column without a jerk | "a column is dragged without a jerk, and the server knows its width then" | forty moves: after each the header is as wide as the pointer says, at once; in no frame narrower than in the one before; header and cells never more than 0.6 pixels apart; afterwards the page says 340 |
| | "a column goes to another place, and one is hidden by the menu" | the order and the menu are the server's, the marks while dragging the browser's |
| A window | "a window is in the middle, is dragged without a jerk, and is made larger" | thirty moves, each within 1.5 pixels at once, never back in any frame; the page knows its place then; a field in it keeps what is in it |
| | "a window stays in sight, and in the middle when there is more in it" | ten lines more, then a browser's window half as large |

And beside them: rows chosen with the pointer and the keys, a jump to the last row and to one in the middle; a list; the
editors of a table's cells with their keys; the list of a combo box at its field, 200 entries, the last one chosen; the calendar's keys;
a table that is where the user had scrolled it after a restart of the server.

## 2. The numbers

| | Budget | Measured |
|---|---|---|
| B-R1, the player | 60 KiB with gzip | 31.6 KiB; 24.9 before this package |
| B-R3, a list of customers with 50 rows | 1 MB for each open page | 0.96 MB; 2.6 before (E-UI28) |
| the server's end | | 66 unit tests |
| in the browser | | 56 tests, 168 runs |

## 3. What was decided on the way

- **The player knows gestures, not controls.** It looks at `data-ui-column`, `role=separator` and the styles `--ui-w…` of a table, and at
  the header and handles of a window. An application's own control that names its parts in the same way gets the same.
- **A table scrolls unless it is told to page.** The plan had let it page on a server because nothing could be measured. A
  table without a height of its own stops at 8192 pixels and says so in the log.
- **What the user is changing is the user's.** The page's word on a style waits until it has heard the last of the gesture.
  Without that a column jumps back with each answer that is on its way.
- **Protocol 3.** The player and the server come from one JAR, so nobody has to do anything; an application that shows a remote page within
  one of its own takes the player of the same version.

## 4. What is not in it

- The widths of columns and the places of windows after a page was built again: `remembered` is for them.
- Several choices in `<select multiple>`: `comboBox` has them.
- A carousel does not advance by itself. `imageCropper` works in the browser only, and comes with R7.

## 5. Not covered

- What E-R5 lists: a native image, the load test, Safari and phones.
- Dragging with a finger. The browser tests use a mouse; the player listens to pointer events, which are one for both.
