package com.anjunar.scalaee.remote

/** What the player says by itself, where the page cannot: when the connection is gone, or the page is (docs/ARCHITECTURE.md
  * 6.4).
  */
final case class RemoteTexts(
    /** While the browser tries to reach the server again. */
    lost: String,
    /** After an action of the user's that failed. */
    failed: String,
    /** When the server has the page no longer. */
    gone: String,
    /** When the page cannot go on. */
    broken: String,
    /** When nobody is signed in any more. */
    login: String,
    /** When too many pages are open. */
    limit: String,
    /** The button that loads the page again. */
    reload: String,
    /** For a browser without scripts. */
    noScript: String
)

object RemoteTexts {

  val English: RemoteTexts = RemoteTexts(
    lost = "The connection is interrupted. What you type is kept.",
    failed = "That did not work. Please try again.",
    gone = "This page has expired. Please load it again.",
    broken = "This page cannot go on. Please load it again.",
    login = "You are no longer signed in.",
    limit = "Too many pages are open. Please close one and load this page again.",
    reload = "Load again",
    noScript = "This page needs JavaScript."
  )

  val German: RemoteTexts = RemoteTexts(
    lost = "Die Verbindung ist unterbrochen. Was Sie tippen, bleibt erhalten.",
    failed = "Das hat nicht geklappt. Bitte versuchen Sie es noch einmal.",
    gone = "Diese Seite ist abgelaufen. Bitte laden Sie sie neu.",
    broken = "Diese Seite kann nicht weiterlaufen. Bitte laden Sie sie neu.",
    login = "Sie sind nicht mehr angemeldet.",
    limit = "Es sind zu viele Seiten offen. Bitte schließen Sie eine und laden Sie diese Seite neu.",
    reload = "Neu laden",
    noScript = "Diese Seite braucht JavaScript."
  )

  val Default: Map[String, RemoteTexts] = Map("en" -> English, "de" -> German)
}
