package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.browser.Engine
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.memory.PageMemory

import scala.concurrent.duration.DurationInt
import scala.util.control.NonFatal

/** Closes what a page remembers (`remembered`, and the entries of its forms), for its browser to keep until the page is made again
  * (docs/ARCHITECTURE.md 16.12). Set with [[RemoteSettings.withStates]]; `EncryptedStates` is the one for a server.
  */
trait RemoteStates {

  /** `state` as the browser keeps it, which must neither understand nor change it: what `open` answers goes into the page. */
  def close(state: String, user: Option[String]): String

  /** What `close` was given, or `None` if that was for another user or too long ago, or if it is anything else. */
  def open(closed: String, user: Option[String]): Option[String]

  /** Gives the page's root what its components need to be remembered. Called before the root is mounted. */
  def provide(root: AbstractComponent): Unit = ()
}

/** What a page remembers, and what its browser has of it. It belongs to the turns of its page.
  *
  * @param closed   what the browser brought along, or `""`
  * @param isShown  whether the browser still shows the page before: then nobody has to be told what came back
  */
private[remote] final class PageStates(states: RemoteStates, user: Option[String], closed: String, isShown: Boolean, address: () => String) {
  private var path   = PageStates.pathOf(address())
  private val before = Option(closed).filter(_.nonEmpty).flatMap(states.open(_, user)).flatMap(PageStates.read(_, path))
  private val memory = new PageMemory(before.getOrElse(Nil), told = !isShown)

  // The state that the browser has: "" for none, and `null` if that is not known. One of another page stays there until this one has
  // something itself: the user may be on the way back there, by a page for signing in.
  private var kept: String | Null = if (before.isEmpty) "" else null

  /** When it makes sense to look again, on the clock of `System.nanoTime`. */
  var due: Long = System.nanoTime()

  def provide(root: AbstractComponent): Unit = {
    PageMemory.context.provide(memory)(using root)
    states.provide(root)
  }

  /** The browser may not have got the last one. */
  def lost(): Unit = kept = null

  /** What the browser is to keep from now on, if that is something else than it has. */
  def next(): Option[String] = {
    val begun = System.nanoTime()
    try {
      val now = PageStates.pathOf(address())
      // The user has gone on, and what was entered there is over.
      if (now != path) memory.forget()
      path = now
      val state = PageStates.write(path, memory.state)
      Option.when(state != kept) {
        val closed = if (state.isEmpty) "" else states.close(state, user)
        kept = state
        closed
      }
      // It takes a twentieth of the page's time at the most, however large its forms are, and also where it fails: who hears of the
      // failure may change the page by that, which is a reason to look again.
    } finally due = System.nanoTime() + math.max(PageStates.Pause, 20 * (System.nanoTime() - begun))
  }
}

private object PageStates {
  private val Pause = 500.millis.toNanos

  /** A browser's message has 64 KiB if the deployment says nothing else, and brings it along. */
  private final val Most = 32 * 1024

  private def pathOf(url: String): String = url.takeWhile(char => char != '?' && char != '#')

  /** The largest entry stays out until the others fit: a page that its browser cannot ask for would be worse. */
  private def write(path: String, entries: Seq[(String, String)]): String =
    if (entries.isEmpty) ""
    else {
      val out = new JsonText().raw('[').string(path)
      entries.foreach((name, value) => out.raw(',').string(name).raw(',').string(value))
      val text = out.raw(']').toString
      if (text.length <= Most) text else { val largest = entries.maxBy(_._2.length); write(path, entries.filter(_ ne largest)) }
    }

  private def read(state: String, path: String): Option[Seq[(String, String)]] =
    try Engine.parseJson(state) match {
        case Vector(from, entries*) if from == path => Some(entries.grouped(2).collect { case Seq(name: String, value: String) => name -> value }.toSeq)
        case _                                      => None
      }
    catch { case NonFatal(_) => None }
}
