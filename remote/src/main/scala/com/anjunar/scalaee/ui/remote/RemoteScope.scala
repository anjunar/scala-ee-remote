package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}

/** What surrounds everything that one page does, such as the contexts of a container (docs/ARCHITECTURE.md 16.9). One is
  * made for each page, by [[RemoteSettings.withScope]].
  */
trait RemoteScope {

  /** `base`, with each of its turns in this scope. */
  def environment(base: UiEnvironment): UiEnvironment = base

  /** Gives the page's root what its components find from there. Called before the root is mounted. */
  def provide(root: AbstractComponent): Unit = ()

  /** The page has ended, and its components are disposed. Called once. */
  def close(): Unit = ()
}

object RemoteScope {

  /** Nothing around a page. */
  val none: RemoteScope = new RemoteScope {}
}
