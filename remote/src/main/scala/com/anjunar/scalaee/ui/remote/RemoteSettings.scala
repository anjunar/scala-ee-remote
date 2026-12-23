package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.component.UiEnvironment
import com.anjunar.scalaee.ui.ssr.UiServer
import com.anjunar.scalaee.websocket.Session

import scala.concurrent.duration.{DurationInt, FiniteDuration}

/** How a [[RemoteUi]] keeps its pages (docs/ARCHITECTURE.md 16.6). */
final class RemoteSettings private (
    /** How long a page lives on without its browser, which finds everything as it was if it comes back in time. */
    val keepFor: FiniteDuration,
    /** How many pages may live at once, with and without a browser. A browser beyond that keeps the page as the server
      * rendered it, and asks again later.
      */
    val maxPages: Int,
    /** How long a new page may load before it is shown as it is by then. What comes later is shown when it comes. */
    val loadFor: FiniteDuration,
    /** The environment of a new page at the URL it is asked for: its error handler, its language and catalogues. */
    val environment: String => UiEnvironment,
    /** What surrounds a new page, at the URL it is asked for and from the connection over which. */
    val scope: (String, Session) => RemoteScope,
    /** The path of the deployment's servlet `RemoteFiles`, or `""` where the pages have no files. */
    val files: String,
    /** What closes the state that a page's browser keeps for the next one, if it does. */
    val states: Option[RemoteStates],
    /** How many characters the long texts may have altogether that the user of a page has in its fields. A browser that tells more has no page
      * any more, and shows what there was.
      */
    val longestText: Int,
    /** How many characters the long texts of all pages may have altogether, not counting 65,536 for each page. A page that is told more ends,
      * and its browser comes back with the text later.
      */
    val mostText: Long,
    /** How long a page goes on that nobody uses, by its caller. */
    val parking: Any => RemoteParking
) {
  def withKeepFor(value: FiniteDuration): RemoteSettings = copy(keepFor = value)
  def withMaxPages(value: Int): RemoteSettings           = copy(maxPages = value)
  def withLoadFor(value: FiniteDuration): RemoteSettings = copy(loadFor = value)
  def withLongestText(characters: Int): RemoteSettings   = copy(longestText = characters)
  def withMostText(characters: Long): RemoteSettings     = copy(mostText = characters)

  /** `whose` answers how long the pages of a caller go on that nobody uses: `_ => RemoteParking.never`, or something else for some. */
  def withParking(whose: Any => RemoteParking): RemoteSettings = copy(parking = whose)

  /** `make` answers a new environment for each page, as `UiServer.environment` does. */
  def withEnvironment(make: String => UiEnvironment): RemoteSettings = copy(environment = make)

  /** `make` answers what surrounds everything that a new page does, such as the contexts of CDI. */
  def withScope(make: (String, Session) => RemoteScope): RemoteSettings = copy(scope = make)

  /** The pages have files, by the servlet `RemoteFiles` that the deployment has below `path`, such as `"/files"`. */
  def withFiles(path: String): RemoteSettings = copy(files = path.stripSuffix("/"))

  /** A page that is made again, after a reload or a restart of the server, has what was entered in its forms and what it `remembered`. */
  def withStates(states: RemoteStates): RemoteSettings = copy(states = Some(states))

  private def copy(
      keepFor: FiniteDuration = keepFor,
      maxPages: Int = maxPages,
      loadFor: FiniteDuration = loadFor,
      environment: String => UiEnvironment = environment,
      scope: (String, Session) => RemoteScope = scope,
      files: String = files,
      states: Option[RemoteStates] = states,
      longestText: Int = longestText,
      mostText: Long = mostText,
      parking: Any => RemoteParking = parking
  ): RemoteSettings = new RemoteSettings(keepFor, maxPages, loadFor, environment, scope, files, states, longestText, mostText, parking)
}

object RemoteSettings {

  /** Kept for 30 seconds, 10,000 pages at once, 5 seconds to load, 4 million characters for a page and 64 million for all, parked by its
    * caller.
    */
  val default: RemoteSettings =
    new RemoteSettings(30.seconds, 10_000, 5.seconds, _ => UiServer.environment(), (_, _) => RemoteScope.none, "", None, 4 * 1024 * 1024, 64L * 1024 * 1024, RemoteParking.byCaller)
}
