package com.anjunar.scalaee.remote.internal

/** What the browser and the server say to each other about their connection (docs/ARCHITECTURE.md 5.2), between the
  * page's own messages, which are JSON arrays: a word, and after it a line `name: value` for each of its values.
  *
  *   - `hello`, the browser's first: `version`, `ticket`, `address`, `language`, `zone`, `window`, and whether it is
  *     `hidden`; one that comes back says which `page` it shows and the last batch it has `applied`, and has the `state`
  *     that a page left here
  *   - `welcome`, the answer: the `page`'s name, a secret of this browser window's. It is another one than the hello's if
  *     the server has no such page any more and has built it again; `lost` says that the hello's `state` was of no use
  *   - `state`: its `data` is what the browser has to keep of the page for the next one, or nothing if there is none
  *   - `left`: of what the user had entered, something has no form on the page as it is now
  *   - `hidden` and `visible`: what became of the page's tab
  *   - `ping` and `pong`: whether the connection still carries anything
  *   - `failed`: something the user did has not worked, and the page goes on
  *   - `bye`: the browser leaves the page for good
  *   - `goodbye`, the server's last: the `reason`, one of those below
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

  /** There are too many pages, or this one became too large. */
  final val Limit = "limit"

  /** Nobody is signed in any more. */
  final val Login = "login"

  /** The page's own failure, after which it cannot go on. */
  final val Broken = "broken"

  /** The browser sent what no player sends. */
  final val Protocol = "protocol"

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
