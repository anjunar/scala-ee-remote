package com.anjunar.scalaee.remote.internal

/** What the browser and the server say to each other about their connection (docs/ARCHITECTURE.md 5.2), between the
  * page's own messages, which are JSON arrays: a word, and after it a line `name: value` for each of its values.
  *
  *   - `hello`, the browser's first: `version`, `ticket`, `address`, `language`, `zone`, `window`, and whether it is
  *     `hidden`; one that comes back says which `page` it shows and the last batch it has `applied`, and has the `state`
  *     that a page left here; one that shows the page's document says how many characters are `served` in it, and gets no
  *     answer before the page has got as far
  *   - `welcome`, the answer: the `page`'s name, a secret of this browser window's. It is another one than the hello's if
  *     the server has no such page any more and has built it again; `lost` says that `all` of the hello's `state` was of
  *     no use, or that `some` of what there was had not been in it
  *   - `state`: its `data` is what the browser has to keep of the page for the next one, or nothing if there is none;
  *     `lost` says that `some` of it was too much
  *   - `left`: of what the user had entered, something has no form on the page as it is now
  *   - `hidden` and `visible`: what became of the page's tab
  *   - `ping` and `pong`: whether the connection still carries anything
  *   - `failed`: something the user did has not worked, and the page goes on
  *   - `bye`: the browser leaves the page for good
  *   - `goodbye`, the server's last: the `reason`, one of those below
  *
  * A message of the browser's that is longer than [[RemoteWord.PartLength]] goes in parts, one right after the other: each
  * has a `+` before it and the last one a `=`. The server answers a part with a `pong`.
  */
private[remote] final class RemoteWord(val word: String, val values: List[(String, String)]) {

  /** The value of this name, empty if there is none. */
  def apply(name: String): String = {
    val found = values.find(_._1 == name)
    if (found.isEmpty) "" else found.get._2
  }

  def text: String = {
    val text = new StringBuilder(word)
    values.foreach { case (name, value) => text.append('\n').append(name).append(": ").append(value.replace('\n', ' ')) }
    text.toString
  }
}

private[remote] object RemoteWord {

  final val Hello   = "hello"
  final val Welcome = "welcome"
  final val Ping    = "ping"
  final val Pong    = "pong"
  final val Failed  = "failed"
  final val State   = "state"
  final val Left    = "left"
  final val Hidden  = "hidden"
  final val Visible = "visible"
  final val Bye     = "bye"
  final val Goodbye = "goodbye"

  // What of a page's state is lost.
  final val AllOfIt  = "all"
  final val SomeOfIt = "some"

  final val Part     = "+"
  final val LastPart = "="

  /** The characters of a part. The server's endpoint takes 512 KiB, and each may have three bytes. */
  final val PartLength = 128 * 1024

  /** The ticket is too old or from another server: the browser gets another one and tries again. */
  final val Ticket = "ticket"

  /** The server stops; it may be back soon. */
  final val Stop = "stop"

  /** The server keeps nothing of the page while nobody uses it. The browser comes back when the user does. */
  final val Parked = "parked"

  /** The browser's end is of another version. */
  final val Version = "version"

  /** The server does not have the page any more. */
  final val Gone = "gone"

  /** Another connection shows the page now. */
  final val Elsewhere = "elsewhere"

  /** The server has as many pages as it can. The browser may try it again, when its user wants something. */
  final val Busy = "busy"

  /** The user has too many pages, or this one became too large. */
  final val Limit = "limit"

  /** The browser has more to say at once than the application takes. */
  final val Large = "large"

  /** Nobody is signed in any more. */
  final val Login = "login"

  /** The page's own failure, after which it cannot go on. */
  final val Broken = "broken"

  /** The browser sent what no player sends. */
  final val Protocol = "protocol"

  // When the page comes alive whose document has this in its start (`Waking`). Without it that is at once.
  final val OnSign  = "sign"
  final val OnTouch = "touch"
  final val Never   = "never"

  /** Whether this is one of the page's own messages. */
  def isPage(message: String): Boolean = message.startsWith("[")

  def apply(word: String, values: (String, String)*): RemoteWord = new RemoteWord(word, values.toList)

  def parse(message: String): RemoteWord = {
    var values = List.empty[(String, String)]
    var from   = message.indexOf('\n')
    val word   = if (from < 0) message else message.substring(0, from)
    while (from >= 0) {
      val next = message.indexOf('\n', from + 1)
      val line = if (next < 0) message.substring(from + 1) else message.substring(from + 1, next)
      val end  = line.indexOf(": ")
      if (end > 0) values = (line.substring(0, end), line.substring(end + 2)) :: values
      from = next
    }
    new RemoteWord(word, values.reverse)
  }
}
