# Contributing to Scala EE Remote

Questions, bug reports and pull requests are welcome, from people who use Scala EE Remote as much as from people
who want to work on it.

## Questions, bugs and ideas

- A question, or an idea to talk over: [Discussions](https://github.com/anjunar/scala-ee-remote/discussions).
- A bug, or a proposal that is concrete: [an issue](https://github.com/anjunar/scala-ee-remote/issues/new/choose).
  The forms ask for what is needed to reproduce it.
- A vulnerability: never in public, but as [SECURITY.md](SECURITY.md) describes.

Write where the problem shows. If its cause is in another member of the family, the issue is moved there.

## Before a larger change

Open an issue or a discussion first, so that the work is not done twice or in a direction the project cannot take.
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) holds the design and the reasons for it, with numbered decisions. A
change that departs from a decision says so and changes the document too.

## Building and testing

[Building from source](README.md#building-from-source) in the README names the tools and the commands. Scala EE UI comes from
its repository, at the commit that `build.sbt` names; the other members it builds on come from Maven Central.

The browser tests (`npm/browser-tests`) run in Chromium, Firefox and WebKit. Run them if your change touches the browser's
program or the connection, and name them in the pull request.

## Pull requests

- Branch from `master`.
- A fix brings a test that fails without it.
- The browser's program (`remote-client`) is written on the browser's own types: one collection of Scala's library would be
  most of it.
- Library code uses no run-time reflection and no class loading by name: what the code has to know about classes comes
  from Scala EE Reflection at build time.
- A change that a user notices gets an entry at the top of [CHANGELOG.md](CHANGELOG.md), under the version that is not
  released yet.
- Code, comments, commit messages and documents are in English. There is no formatter: keep to the style of the file
  you change.
- One pull request, one subject. Say what changes for a user and why, not only what the code does.

## Licence

Scala EE Remote is under the [MIT licence](LICENSE). By contributing you agree that your contribution is under the
same licence.
