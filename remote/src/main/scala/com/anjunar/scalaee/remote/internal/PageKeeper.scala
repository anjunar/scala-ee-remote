package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.remote.{PageRequest, RemoteSettings}
import com.anjunar.scalaee.ui.component.UiDispatcher
import com.anjunar.scalaee.ui.memory.PageMemory

import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** Gives a page's browser what it has to keep for the page that follows (docs/ARCHITECTURE.md 5.4): soon after each change,
  * and at once before the page ends. It is all in the page's turn.
  *
  * @param isKept
  *   whether the browser has something of a page before
  */
private[remote] final class PageKeeper(
    page: RemotePage,
    settings: RemoteSettings,
    sealer: PageStates#Sealer,
    memory: PageMemory,
    isKept: Boolean,
    address: () => String,
    dispatcher: UiDispatcher
) {
  import PageKeeper.*

  private var known: Option[PageState]  = Option.when(!isKept)(PageState("", Nil)) // what the browser has
  private var path                      = ""
  private var takenAt                   = 0L
  private var pause                     = Pause
  private var isWaiting                 = false
  private var isOwnTurn                 = false
  private var isOff                     = false
  private var isWarned                  = false

  /** At the end of a turn, after which anything may be different. */
  def settled(): Unit =
    if (isOwnTurn) isOwnTurn = false
    else if (!isOff && !isWaiting && page.isConnected) {
      val since = System.nanoTime() - takenAt
      if (takenAt == 0 || since >= pause) take()
      else {
        isWaiting = true
        val _ = dispatcher.schedule((pause - since).nanos) {
          isWaiting = false
          isOwnTurn = true
          take()
        }
      }
    }

  /** Another connection: what went over the one before may not have arrived. */
  def again(): Unit = {
    if (takenAt != 0) known = None
    takenAt = 0
  }

  /** Looks at the page, and tells the browser if something is different. */
  def take(): Unit = if (!isOff) {
    val begin = System.nanoTime()
    try {
      val now = PageRequest.path(address())
      // The user went elsewhere, and what was entered there and nobody asked for is over.
      if (path.nonEmpty && now != path) memory.forget()
      path = now
      val entries = memory.state
      val state   = PageState(if (entries.isEmpty) "" else now, entries)
      if (!known.contains(state)) {
        known = Some(state)
        val (text, isAll) = sealing(state)
        page.tell(if (isAll) RemoteWord(RemoteWord.State, "data" -> text) else RemoteWord(RemoteWord.State, "data" -> text, "lost" -> RemoteWord.SomeOfIt))
      }
    } catch {
      case NonFatal(error) =>
        isOff = true
        RemoteLog.error(s"$page cannot tell what it would lose, and keeps nothing for the next one.", error)
    }
    takenAt = System.nanoTime()
    pause = math.max(Pause, (takenAt - begin) * MostOfTime)
  }

  /** The largest entries stay out until the others fit. The browser hears of it: what it still shows of them itself is
    * the only thing that is left then.
    */
  private def sealing(state: PageState): (String, Boolean) =
    if (state.entries.isEmpty && state.isAll) ("", true)
    else {
      val text = sealer.seal(state)
      if (text.length <= settings.maxStateSize || state.entries.isEmpty) (text, state.isAll)
      else {
        val largest = state.entries.maxBy(_._2.length)
        if (!isWarned) {
          isWarned = true
          RemoteLog.warning(s"$page has more to keep than ${settings.maxStateSize} characters. '${largest._1.takeWhile(_ >= ' ')}' is lost with it, unless its browser still shows it.")
        }
        sealing(state.copy(entries = state.entries.filter(_ ne largest), isAll = false))
      }
    }
}

private object PageKeeper {

  /** Between two looks, in nanoseconds: what is typed faster is one change. */
  final val Pause = 500L * 1000000

  /** A look that takes long comes less often: it takes one part of so many of the page's time. */
  final val MostOfTime = 20L
}
