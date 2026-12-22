package com.anjunar.scalaee.remote.client

import org.scalajs.dom

import scala.scalajs.js

/** How far the window, and what else scrolls around the page, was scrolled at each name, for the way back to it
  * (docs/ARCHITECTURE.md 6.6). A document that is loaded again finds what the one before has remembered.
  *
  * A browser restores that by itself, but only if the page is there at once. Here it comes over the network, later, and
  * its lists later still, so that the way there is tried again whenever the page has changed, until it is as long as it
  * was or the user scrolls.
  */
private[client] final class Positions(around: dom.Element | Null, storage: String) {
  import Positions.*

  private val kept                                 = remembered(storage)
  private var wanted: js.UndefOr[js.Array[Double]] = js.undefined
  private var until                                = 0.0

  /** The element that scrolls the page, if it is not the window. */
  private def scroller: js.Dynamic | Null = {
    var element: dom.Element | Null = around
    while (element != null && !scrolls(element.asInstanceOf[js.Dynamic])) element = element.asInstanceOf[js.Dynamic].parentElement.asInstanceOf[dom.Element | Null]
    element.asInstanceOf[js.Dynamic | Null]
  }

  private def scrolls(element: js.Dynamic): Boolean =
    element.scrollHeight.asInstanceOf[Double] > element.clientHeight.asInstanceOf[Double] && {
      val overflow = js.Dynamic.global.getComputedStyle(element).overflowY.asInstanceOf[String]
      overflow == "auto" || overflow == "scroll"
    }

  /** Keeps the place under `name`. On the way back to one it is still that one: what the browser says until then is how far
    * a page can be scrolled that is not all there.
    */
  def keep(name: String): Unit = {
    val inner = scroller
    // The name moves to the end: the first ones go first.
    js.special.delete(kept, name)
    kept.updateDynamic(name)(
      if (wanted.isDefined && js.Date.now() <= until) wanted.get
      else js.Array(dom.window.scrollX, dom.window.scrollY, if (inner == null) 0.0 else inner.scrollTop.asInstanceOf[Double])
    )
    val names = js.Object.keys(kept.asInstanceOf[js.Object])
    if (names.length > MostNames) js.special.delete(kept, names(0))
  }

  def want(name: String): Unit = {
    wanted = kept.selectDynamic(name).asInstanceOf[js.UndefOr[js.Array[Double]]]
    until = js.Date.now() + WantedFor
  }

  def forget(): Unit = wanted = js.undefined

  def isWanted: Boolean = wanted.isDefined

  def restore(): Unit = if (wanted.isDefined) {
    val place = wanted.get
    val inner = scroller
    dom.window.asInstanceOf[js.Dynamic].scrollTo(place(0), place(1))
    if (inner != null) inner.scrollTop = place(2)
    val isThere = js.Math.abs(dom.window.scrollY - place(1)) < 2 &&
      (if (inner == null) place(2) == 0 else js.Math.abs(inner.scrollTop.asInstanceOf[Double] - place(2)) < 2)
    if (isThere || js.Date.now() > until) forget()
  }

  def remember(): Unit =
    try dom.window.sessionStorage.setItem(storage, js.JSON.stringify(kept.asInstanceOf[js.Any]))
    catch { case _: Throwable => () } // a browser may not allow it
}

private object Positions {
  private final val MostNames = 200

  /** How long a page may take until it is as long as it was, in milliseconds. */
  private final val WantedFor = 5000

  private def remembered(storage: String): js.Dynamic = {
    val stored: js.Any | Null =
      try {
        val text = dom.window.sessionStorage.getItem(storage)
        if (text == null) null else js.JSON.parse(text)
      } catch { case _: Throwable => null }
    (if (stored == null || js.typeOf(stored) != "object") new js.Object else stored).asInstanceOf[js.Dynamic]
  }
}
