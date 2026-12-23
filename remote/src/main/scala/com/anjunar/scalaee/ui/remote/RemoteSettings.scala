package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.component.UiEnvironment
import com.anjunar.scalaee.ui.ssr.UiServer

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
    val environment: String => UiEnvironment
) {
  def withKeepFor(value: FiniteDuration): RemoteSettings = copy(keepFor = value)
  def withMaxPages(value: Int): RemoteSettings           = copy(maxPages = value)
  def withLoadFor(value: FiniteDuration): RemoteSettings = copy(loadFor = value)

  /** `make` answers a new environment for each page, as `UiServer.environment` does. */
  def withEnvironment(make: String => UiEnvironment): RemoteSettings = copy(environment = make)

  private def copy(
      keepFor: FiniteDuration = keepFor,
      maxPages: Int = maxPages,
      loadFor: FiniteDuration = loadFor,
      environment: String => UiEnvironment = environment
  ): RemoteSettings = new RemoteSettings(keepFor, maxPages, loadFor, environment)
}

object RemoteSettings {

  /** Kept for 30 seconds, 10,000 pages at once, 5 seconds to load. */
  val default: RemoteSettings = new RemoteSettings(30.seconds, 10_000, 5.seconds, _ => UiServer.environment())
}
