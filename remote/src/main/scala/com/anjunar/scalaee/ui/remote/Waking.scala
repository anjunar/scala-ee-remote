package com.anjunar.scalaee.ui.remote

import scala.concurrent.duration.{Duration, DurationInt}

/** When a page comes alive whose document a browser shows (docs/ARCHITECTURE.md 16.14): what [[RemoteClient.script]] says in the document.
  * Until then the server has nothing of the page, and its user can read it and follow its links. What they enter and click before
  * it is there, it gets when it is.
  */
enum Waking(private[remote] val name: String) {

  /** As soon as the document is there. */
  case AtOnce extends Waking("")

  /** With the first sign of a human: the pointer moves, a finger is on the screen, something is scrolled or a key pressed. */
  case OnSign extends Waking("sign")

  /** When the user wants something of the page: they click where no link is, enter something, or scroll a list. */
  case OnTouch extends Waking("touch")
}

/** How long a page goes on that nobody uses. After that it is parked: the server has it no more, and the browser goes on showing it. With
  * the next sign of its user it is made again, as after a restart of the server.
  *
  * @param idleFor   without anything that its user does
  * @param hiddenFor in a window or a tab that is not seen
  */
final case class RemoteParking(idleFor: Duration, hiddenFor: Duration) {
  private[remote] def isDue(idle: Int, hidden: Int): Boolean = idle.seconds >= idleFor || hidden.seconds >= hiddenFor
}

object RemoteParking {

  /** 30 minutes, and 5 if the page is hidden, for who is signed in; 5 minutes and one for everybody else: they are many, and most do not come
    * back.
    */
  val byCaller: Any => RemoteParking = {
    case RemoteCaller(_, Some(_)) => RemoteParking(30.minutes, 5.minutes)
    case _                        => RemoteParking(5.minutes, 1.minute)
  }

  /** The page lives as long as its browser shows it. */
  val never: RemoteParking = RemoteParking(Duration.Inf, Duration.Inf)
}
