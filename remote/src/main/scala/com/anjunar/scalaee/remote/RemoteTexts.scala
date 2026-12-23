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
    /** When the server has as many pages as it can, and this one stays a document. */
    busy: String,
    /** When a text that the user has entered is longer than the application takes. */
    large: String,
    /** The button that loads the page again. */
    reload: String,
    /** When what the user had entered cannot be read any more. */
    lostEntries: String,
    /** When what the user had entered has no form on the page as it is now. */
    openEntries: String,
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
    busy = "There is a lot going on here right now. You can read on. Please try again in a moment.",
    large = "A text on this page is too long to be sent. Copy what you still need, and load the page again.",
    reload = "Load again",
    lostEntries = "Not everything you had entered and not saved could be restored. Please check.",
    openEntries = "What you had entered and not saved is still there. It comes back when you open its form again.",
    noScript = "This page needs JavaScript."
  )

  val German: RemoteTexts = RemoteTexts(
    lost = "Die Verbindung ist unterbrochen. Was Sie tippen, bleibt erhalten.",
    failed = "Das hat nicht geklappt. Bitte versuchen Sie es noch einmal.",
    gone = "Diese Seite ist abgelaufen. Bitte laden Sie sie neu.",
    broken = "Diese Seite kann nicht weiterlaufen. Bitte laden Sie sie neu.",
    login = "Sie sind nicht mehr angemeldet.",
    limit = "Es sind zu viele Seiten offen. Bitte schließen Sie eine und laden Sie diese Seite neu.",
    busy = "Hier ist gerade viel los. Sie können weiterlesen. Bitte versuchen Sie es gleich noch einmal.",
    large = "Ein Text auf dieser Seite ist zu lang und kann nicht gesendet werden. Kopieren Sie, was Sie noch brauchen, und laden Sie die Seite neu.",
    reload = "Neu laden",
    lostEntries = "Nicht alles, was Sie eingegeben und nicht gespeichert hatten, konnte wiederhergestellt werden. Bitte prüfen Sie es.",
    openEntries = "Ihre nicht gespeicherten Eingaben sind noch da. Sie kommen zurück, wenn Sie das Formular wieder öffnen.",
    noScript = "Diese Seite braucht JavaScript."
  )

  val Default: Map[String, RemoteTexts] = Map("en" -> English, "de" -> German)
}
