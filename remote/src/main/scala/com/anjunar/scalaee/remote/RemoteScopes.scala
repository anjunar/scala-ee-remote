package com.anjunar.scalaee.remote

import com.anjunar.scalaee.servlet.http.HttpServletRequest
import com.anjunar.scalaee.ui.component.{AbstractComponent, UiEnvironment}

/** What an application's pages run in besides their own turns (docs/ARCHITECTURE.md 7.4): the contexts of a container, for
  * one. `scala-ee-remote-cdi` has them for CDI.
  */
trait RemoteScopes {

  /** A browser connects. This runs in the request it connects with, on its thread and with everything that surrounds a
    * request there. What it returns is called when the connection opens a page, later and elsewhere.
    */
  def arrive(request: HttpServletRequest): PageRequest => RemoteScope
}

object RemoteScopes {

  /** Pages that run in nothing else. */
  val None: RemoteScopes = _ => _ => new RemoteScope {}
}

/** What one page runs in, from its first turn to its last. */
trait RemoteScope {

  /** The page's environment, with every task of its dispatcher in this scope. */
  def environment(base: UiEnvironment): UiEnvironment = base

  /** Gives the page's component, before it is mounted, what its tree finds in its context. */
  def provide(page: AbstractComponent): Unit = ()

  /** The page has ended. This is its last turn. */
  def close(): Unit = ()
}
