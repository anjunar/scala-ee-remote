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
    val parking: Any => RemoteParking,
    /** How many pages may live at once of those that count for the same one, by [[countedFor]]. */
    val maxPagesEach: Int,
    /** For whom a page counts, by its caller and the address that its browser has come from, if that is known; `None` for nobody. */
    val countedFor: (Any, Option[String]) => Option[Any],
    /** How many events a second a page takes from its browser, and ten times as many at once. */
    val mostEvents: Int
) {
  def withKeepFor(value: FiniteDuration): RemoteSettings = copy(keepFor = value)
  def withMaxPages(value: Int): RemoteSettings           = copy(maxPages = value)

  /** No more than `value` pages live at once for the same one, with and without a browser, so that nobody takes the room of all others. A
    * browser beyond that keeps the page as the server rendered it, as one beyond [[maxPages]] does.
    *
    * `whose` says who that is. Without it a page counts for the user who is signed in, and else for the address that the browser has come
    * from, whatever sessions it has: [[RemoteSettings.byUserOrAddress]]. That address is what the endpoint's [[RemoteHandshake]] says. '''Behind
    * a proxy it must not be the proxy's''', or all visitors together have as many pages as one is to have.
    */
  def withMaxPagesEach(value: Int, whose: (Any, Option[String]) => Option[Any] = RemoteSettings.byUserOrAddress): RemoteSettings = {
    require(value > 0, "Nobody would have a page.")
    copy(maxPagesEach = value, countedFor = whose)
  }

  def withLoadFor(value: FiniteDuration): RemoteSettings = copy(loadFor = value)
  def withLongestText(characters: Int): RemoteSettings   = copy(longestText = characters)
  def withMostText(characters: Long): RemoteSettings     = copy(mostText = characters)

  /** A page takes no more than `perSecond` events of its browser, and ten times as many at once. One that is told more ends, and its browser comes
    * back later with what was entered. The browser's program sends what comes in runs, such as a pointer's moves, only as fast as it is answered.
    */
  def withMostEvents(perSecond: Int): RemoteSettings = {
    require(perSecond > 0, "Nobody could do anything.")
    copy(mostEvents = perSecond)
  }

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
      parking: Any => RemoteParking = parking,
      maxPagesEach: Int = maxPagesEach,
      countedFor: (Any, Option[String]) => Option[Any] = countedFor,
      mostEvents: Int = mostEvents
  ): RemoteSettings =
    new RemoteSettings(keepFor, maxPages, loadFor, environment, scope, files, states, longestText, mostText, parking, maxPagesEach, countedFor, mostEvents)
}

object RemoteSettings {

  /** Kept for 30 seconds, 10,000 pages at once and as many of them for anybody, 5 seconds to load, 4 million characters for a page and 64
    * million for all, parked by its caller, 300 events a second.
    */
  val default: RemoteSettings =
    new RemoteSettings(
      30.seconds, 10_000, 5.seconds, _ => UiServer.environment(), (_, _) => RemoteScope.none, "", None, 4 * 1024 * 1024, 64L * 1024 * 1024, RemoteParking.byCaller,
      Int.MaxValue, (_, _) => None, 300
    )

  /** A page counts for the user who is signed in, and else for the address that it is asked from. Of one of IPv6 that is the network, its
    * first 64 bits: whoever has one address of it has all of them.
    */
  val byUserOrAddress: (Any, Option[String]) => Option[Any] = {
    case (RemoteCaller(_, Some(user)), _) => Some("user" -> user)
    case (_, address)                     => address.map("address" -> networkOf(_))
  }

  private[remote] def networkOf(address: String): String = {
    // The zone of a link and the brackets of a URL say nothing of whose it is.
    val plain = address.stripPrefix("[").takeWhile(char => char != '%' && char != ']').toLowerCase
    val (colon, dot) = (plain.indexOf(':'), plain.indexOf('.'))
    if (colon < 0) plain
    // One of IPv4, with a port behind it as some proxies say it, or as it is written among those of IPv6.
    else if (dot >= 0) if (dot < colon) plain.take(colon) else plain.substring(plain.lastIndexOf(':') + 1)
    else {
      def groups(part: String): Seq[String] = part.split(':').toSeq.filter(_.nonEmpty).map(_.dropWhile(_ == '0')).map(group => if (group.isEmpty) "0" else group)
      val gap  = plain.indexOf("::")
      val all  = if (gap < 0) groups(plain) else {
        val (before, after) = (groups(plain.take(gap)), groups(plain.drop(gap)))
        before ++ Seq.fill(8 - before.size - after.size)("0") ++ after
      }
      // Those that begin with nothing are of no network: IPv4 again, and this computer itself.
      if (all.take(4).forall(_ == "0")) all.mkString(":") else all.take(4).mkString(":")
    }
  }
}
