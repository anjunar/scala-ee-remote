# E-R5 — Pages that come back

Kind: experiment and build, 2026-12-22. ARCHITECTURE 5.2, 5.4 to 5.6 and 6.7. Package R5 of the plan. Its done: the server stops
and starts while a form with two new rows is half filled in, and afterwards everything is there with the cursor in the same field; the
same after a hidden tab and after a release with another field in the model; if somebody has changed or issued the record
meanwhile, nothing is lost without a word and nothing is overwritten; after saving, a reload shows no old draft; B-R4.

Setup: as in E-R4, with Scala EE ORM 1.1.0 for its entities, without a database. The browser tests start, stop and kill servers of their
own. Other builds ran on the machine.

## 1. The package's done

| | Shown by `resume.spec.mjs` and | Result |
|---|---|---|
| A restart in the middle of a form | "a restart in the middle of a form" | two new rows, one half filled in; the cursor between two digits; what was typed while there was no server; password, search, two scroll positions; saving works |
| A server that is killed | "another release" | what was entered up to half a second before is there |
| A hidden tab | "a hidden page is let go" (with a second instead of five minutes) | the same, and nothing on the screen moves |
| Another release | "another release", `JsonFormsSuite` | a member more has its initial value, a member less is left out |
| Somebody else has saved | two tests, `JsonFormsSuite`, `OrmFormsSuite` | theirs is shown; "Use my entries" puts what was entered into it, with their other changes; the record is untouched until the user saves |
| Issued meanwhile | "entries whose form is not there any more" | the page has no form, and the player says that there are entries |
| After saving | "a reload says what is back" | nothing comes back |

## 2. The numbers

| | Budget | Measured |
|---|---|---|
| B-R4, built again after a hidden tab, from the user's return until the page can be used | 1 s | Chromium 58 and 70 ms, Firefox 20 and 38 ms, WebKit 85 and 103 ms, on this machine without a network |
| B-R4, back within the grace period | 300 ms | as in E-R3: Chromium 9 to 19 ms, WebKit 104 to 175 ms, Firefox 245 to 399 ms, which waits by itself before it opens a WebSocket again |
| B-R1, the player | 60 KiB with gzip | 24.9 KiB; 22.3 before this package |
| the server's end | | 65 unit tests |
| in the browser | | 43 tests, 129 runs |

## 3. What was decided on the way

- **The first way to hand over what was typed was wrong.** It took what the user had typed in the last three seconds. A server
  that is away for longer loses what was typed before. Now the server says with each `state` what it knew, and everything the user has
  typed since goes over.
- **A server that is killed has not said goodbye.** The first version sent the state only at an orderly end. On Windows a
  process that is ended has no other way, and a crash never has. So it is sent after each change, at most twice a second.
- **An ORM's new record has an identity from the beginning**, another one in every page. "The same record" therefore
  also asks for the version, which is below zero until the record is saved.
- **An address that changes is not always another place.** A page keeps its search in the query. Only another path drops what was
  kept.
- **A page that breaks with what was kept** would break again with each reload. It is forgotten when a page cannot be shown within its
  first ten seconds.

## 4. What is not in it

- Structure that was changed in the last half second before a server is killed: a row that was added then is gone. What is typed into
  a field on the screen is not.
- Values of components that nobody has named: an open menu, the page of a table. `remembered` is for those that matter.
- Files that were chosen and not saved. A page with an upload under way is not parked; a restart loses it.
- A reference that was changed comes back unloaded.

## 5. Not covered

- What E-R4 lists: a native image, the load test, Safari and phones.
- Five and thirty minutes were tried with one and with three seconds.
- Two servers with one secret behind one address were not tried together; `PageStatesSuite` shows that a second one reads what the first
  wrote.

## 6. How to repeat it

As in E-R4.
