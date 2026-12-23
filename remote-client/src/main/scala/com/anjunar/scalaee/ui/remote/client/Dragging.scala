package com.anjunar.scalaee.ui.remote.client

import com.anjunar.scalaee.ui.browser.{Watch, WindowPlace}
import com.anjunar.scalaee.ui.remote.client.RemoteClient.Looking
import org.scalajs.dom

import scala.scalajs.js
import scala.scalajs.js.special.strictEquals

/** What follows the user's pointer and cannot wait for the server (docs/ARCHITECTURE.md 16.15): the columns of a table (`Watch.Columns`),
  * which are made wider and moved, and a window (`Watch.Window`), which stays in sight besides. What it has to know of them the page has
  * written into their attributes and styles.
  *
  * @param tell
  *   what the server is to hear of something that is looked after: the newest is enough
  * @param release
  *   sends what waits to be told
  */
private[client] final class Dragging(window: dom.Window, tell: js.Function2[Looking, js.Array[Double], Unit], release: js.Function0[Unit]) {
  import Dragging.*
  import WindowPlace.*

  // What the user has in their hands, with which pointer and from where, and what is to happen as it moves and at the end.
  private var held: Looking                          = null
  private var down: dom.PointerEvent                 = null
  private var move: js.Function1[dom.PointerEvent, Unit] = null
  private var end: js.Function1[Boolean, Unit]       = null
  // The click with which a column was moved does not sort it.
  private var swallowsClick                          = false

  /** Before all other listeners of the page: an Escape that ends a drag closes nothing. */
  def listen(): Unit =
    js.Array("pointerdown", "pointermove", "pointerup", "pointercancel", "blur", "keydown", "click").asInstanceOf[js.Dynamic]
      .forEach(((kind: String) => window.addEventListener(kind, follow, true)): js.Function1[String, Unit])

  private val follow: js.Function1[dom.Event, Unit] = event => {
    val kind   = event.`type`
    val source = event.asInstanceOf[js.Dynamic]
    if (kind == "pointerdown") swallowsClick = false
    else if (kind == "click") {
      // That of a key counts.
      if (swallowsClick && !strictEquals(source.detail, 0)) take(event)
      swallowsClick = false
    } else if (held != null) {
      if (kind == "blur") { if (event.target eq window) stop(false) }
      else if (kind == "keydown") {
        if (strictEquals(source.key, "Escape")) {
          take(event)
          stop(false)
        }
      } else if (strictEquals(source.pointerId, down.pointerId)) {
        if (kind == "pointermove") move(event.asInstanceOf[dom.PointerEvent]) else stop(kind == "pointerup")
      }
    }
  }

  private def take(event: dom.Event): Unit = {
    event.preventDefault()
    event.stopImmediatePropagation()
  }

  /** The user has let go, if `isDone`, or something has come between. */
  def stop(isDone: Boolean): Unit =
    if (held != null) {
      held = null
      end(isDone)
      release()
    }

  /** Whether the user has this one in their hands; with `null`, nothing. */
  def isHeld(looking: Looking): Boolean = held eq looking

  /** Whether the user changes this style of `element` by what is looked after here. */
  def sets(looking: Looking, element: dom.Element, style: String): Boolean =
    if (looking.kind == Watch.Window) looking.nodes(0).eq(element) && (style == "left" || style == "top" || style == "width" || style == "height")
    else style == looking.style && looking.nodes(1).eq(element)

  /** The pointer goes down somewhere in what is looked after. */
  def begin(looking: Looking, event: dom.PointerEvent): Unit = {
    val node = looking.nodes(0)
    if (looking.kind == Watch.Columns) {
      val edge   = closest(event, "[role=separator][data-ui-column]", node)
      val header = closest(event, "[data-ui-moves]", node)
      if (edge != null) widen(looking, event, edge) else if (header != null) carry(looking, event, header)
    } else if (looking.kind == Watch.Window) {
      val edge   = closest(event, ".ui-window__handle", node)
      val header = closest(event, ".ui-window__header", node)
      if (edge != null) resize(looking, event, edge)
      else if (header != null && closest(event, "button", node) == null) {
        val (left, top) = (lengthOf(node, "left"), lengthOf(node, "top"))
        hold(looking, event, header) { next =>
          looking.isMoved = true
          setLength(node, "left", left + next.clientX - event.clientX)
          setLength(node, "top", top + next.clientY - event.clientY)
          place(looking, isInDoubt = true)
        }(_ => tell(looking, placeOf(looking)))
      }
    }
  }

  private def hold(looking: Looking, event: dom.PointerEvent, handle: dom.Element)(moving: js.Function1[dom.PointerEvent, Unit])(
      ending: js.Function1[Boolean, Unit]
  ): Unit = {
    stop(false)
    held = looking
    down = event
    move = moving
    end = ending
    // Neither is text chosen, nor does a cell's editor lose the focus.
    event.preventDefault()
    handle.setPointerCapture(event.pointerId)
  }

  /** Makes a column as wide as the pointer says. A group has no width of its own: the page says how its columns share it. */
  private def widen(looking: Looking, event: dom.PointerEvent, edge: dom.Element): Unit = {
    val table     = looking.nodes(1)
    val column    = numberIn(edge.getAttribute("data-ui-column"), 0)
    val style     = "--ui-w" + column
    def shown     = numberIn(table.style.getPropertyValue(style), -1)
    val from      = if (shown < 0) numberIn(edge.getAttribute("aria-valuenow"), 0) else shown
    val narrowest = numberIn(edge.getAttribute("aria-valuemin"), 0)
    val widest    = numberIn(edge.getAttribute("aria-valuemax"), Double.PositiveInfinity)
    var least     = narrowest
    var most      = widest
    var set       = from
    var told      = from
    if (shown >= 0) looking.style = style
    hold(looking, event, edge) { next =>
      if (shown >= 0 && shown != set) {
        // The page says otherwise, since the other columns do not give more: as far as this it goes for now.
        set = shown
        least = if (set > told) set else narrowest
        most = if (set < told) set else widest
      }
      val wanted = within(from + js.Math.round(next.clientX - event.clientX) * directionOf(table), narrowest, widest)
      if (wanted != told) {
        told = wanted
        tell(looking, js.Array(column, 0, wanted))
      }
      if (shown >= 0) {
        set = within(wanted, least, most)
        table.style.setProperty(style, s"${set}px")
      }
    }(_ => ())
  }

  /** Takes a column to another place by its header, once the pointer has gone a bit: until then it is a click. */
  private def carry(looking: Looking, event: dom.PointerEvent, header: dom.Element): Unit = {
    val area                = looking.nodes(0).parentElement
    var place               = -1
    var marked: dom.Element = null
    def mark(next: dom.Element, name: String): Unit = {
      if (marked != null) {
        marked.classList.remove(Before)
        marked.classList.remove(After)
      }
      marked = next
      if (next != null) next.classList.add(name)
    }
    hold(looking, event, header) { next =>
      if (js.Math.hypot(next.clientX - event.clientX, next.clientY - event.clientY) >= 5) swallowsClick = true
      if (swallowsClick) {
        header.classList.add(Carried)
        // The first one whose middle the pointer has not passed is the one that the column comes before. They need not be in their order.
        val headers = listed(looking.nodes(0).querySelectorAll("[role=columnheader][data-ui-column]"))
        headers.sort(((one, other) => indexOf(one) - indexOf(other)): js.Function2[dom.Element, dom.Element, Double])
        val isOver = isIn(area.getBoundingClientRect(), next)
        place = if (isOver) headers.findIndex(((other: dom.Element) => {
          val box = other.getBoundingClientRect()
          (next.clientX - (box.left + box.right) / 2) * directionOf(looking.nodes(1)) < 0
        }): js.Function1[dom.Element, Boolean]).asInstanceOf[Int] else -1
        if (!isOver) mark(null, "")
        else if (place >= 0) mark(headers.selectDynamic(place.toString).asInstanceOf[dom.Element], Before)
        else {
          place = headers.length.asInstanceOf[Int]
          mark(headers.selectDynamic((place - 1).toString).asInstanceOf[dom.Element], After)
        }
      }
    } { isDone =>
      mark(null, "")
      header.classList.remove(Carried)
      if (isDone && place >= 0) {
        looking.told = ""
        tell(looking, js.Array(numberIn(header.getAttribute("data-ui-column"), 0), 1, place))
      }
    }
  }

  /** Moves the edge or the corner of a window that `edge` stands for; the one across from it stays. */
  private def resize(looking: Looking, event: dom.PointerEvent, edge: dom.Element): Unit = {
    val node   = looking.nodes(0)
    val name   = edge.getAttribute("class")
    val sides  = name.substring(name.lastIndexOf("--") + 2)
    val across = node.parentElement.clientWidth - Margin
    val left   = lengthOf(node, "left")
    val top    = lengthOf(node, "top")
    val width  = Math.min(Math.min(widthOf(node), Widest), across - Margin)
    val height = Math.min(heightOf(node), Highest)

    def along(before: String, after: String, start: String, length: String, from: Double, size: Double, most: Double, distance: Double): Unit = {
      if (sides.indexOf(after) >= 0) setLength(node, length, within(size + distance, Smallest, most - from))
      if (sides.indexOf(before) >= 0) {
        val now = within(size - distance, Smallest, if (start == "left") from + size - Margin else Double.PositiveInfinity)
        setLength(node, length, now)
        setLength(node, start, from + size - now)
      }
    }
    hold(looking, event, edge) { next =>
      along("w", "e", "left", "width", left, width, across, next.clientX - event.clientX)
      along("n", "s", "top", "height", top, height, Double.PositiveInfinity, next.clientY - event.clientY)
    }(_ => tell(looking, placeOf(looking)))
  }

  /** Puts a window where it belongs, `[whether it is to be placed, whether in the middle, else how far from the corner, whether it is as high
    * as its content]`, and one that the user has moved or that `isInDoubt` back into sight.
    */
  def place(looking: Looking, isInDoubt: Boolean): Unit = {
    val node       = looking.nodes(0)
    val numbers    = looking.numbers
    val isCentered = numbers(1) != 0
    val growsAlone = numbers(3) != 0
    val isToPlace  = numbers(0) != 0 && !looking.isMoved
    if (isToPlace || growsAlone || isInDoubt) {
      val part = visiblePart(node.parentElement.asInstanceOf[dom.HTMLElement])

      def along(style: String, start: Double, extent: Double, size: Double): Unit =
        setLength(node, style,
          if (!isToPlace) clamp(start, extent, lengthOf(node, style), size)
          else if (isCentered) center(start, extent, Math.min(size, extent - 2 * Margin))
          else WindowPlace.place(start, extent, numbers(2), size))

      along("left", part(0), part(2), widthOf(node))
      along("top", part(1), part(3), heightOf(node))
      // One in the middle stays there when what is in it makes it higher.
      if (!isCentered || !growsAlone) numbers(0) = 0
    }
  }

  /** What the server hears of a window. */
  def placeOf(looking: Looking): js.Array[Double] = {
    val node = looking.nodes(0)
    js.Array(lengthOf(node, "left"), lengthOf(node, "top"), widthOf(node), heightOf(node), if (looking.isMoved) 1 else 0)
  }

  /** How wide the column at `place` of a table has to be for what is in the cells that there are, header and all. */
  def widthFor(table: dom.Element, place: Double): Double = {
    val cells  = listed(table.querySelectorAll(s"[role=columnheader][data-ui-column][aria-colindex='$place'],[role=gridcell][aria-colindex='$place']:not(.ui-table-cell-empty)"))
    val styles = js.Array[String]()
    var widest = 0.0
    // All of them before the first is measured, so that the browser lays the table out once.
    cells.forEach(((cell: dom.HTMLElement) => {
      styles.push(cell.style.cssText)
      cell.style.cssText += ";width:max-content;min-width:0;max-width:none"
    }): js.Function1[dom.HTMLElement, Unit])
    cells.forEach(((cell: dom.HTMLElement) => widest = Math.max(widest, Math.ceil(cell.getBoundingClientRect().width))): js.Function1[dom.HTMLElement, Unit])
    cells.forEach(((cell: dom.HTMLElement, i: Int) => cell.style.cssText = styles(i)): js.Function2[dom.HTMLElement, Int, Unit])
    widest
  }
}

private object Dragging {
  private final val Before  = "ui-table-column-drop-before"
  private final val After   = "ui-table-column-drop-after"
  private final val Carried = "ui-table-column-dragging"

  private def closest(event: dom.Event, selector: String, outer: dom.Element): dom.Element = {
    val found = event.target.asInstanceOf[dom.Element].closest(selector)
    if (found != null && outer.contains(found)) found else null
  }

  /** The number that `text` begins with. */
  private def numberIn(text: String, otherwise: Double): Double = {
    val number = js.Dynamic.global.parseFloat(text).asInstanceOf[Double]
    if (number != number) otherwise else number
  }

  private def lengthOf(node: dom.HTMLElement, style: String): Double             = numberIn(node.style.getPropertyValue(style), 0)
  private def widthOf(window: dom.HTMLElement): Double                           = numberIn(window.style.width, window.offsetWidth)
  private def heightOf(window: dom.HTMLElement): Double                          = numberIn(window.style.height, window.offsetHeight)
  private def setLength(node: dom.HTMLElement, style: String, length: Double): Unit = node.style.setProperty(style, s"${js.Math.round(length)}px")
  private def within(value: Double, least: Double, most: Double): Double          = Math.max(least, Math.min(value, most))
  private def indexOf(header: dom.Element): Double                               = numberIn(header.getAttribute("aria-colindex"), 0)
  private def directionOf(table: dom.Element): Int                               = if (table.getAttribute("dir") == "rtl") -1 else 1
  private def isIn(box: dom.DOMRect, at: dom.PointerEvent): Boolean              =
    at.clientX >= box.left && at.clientX <= box.right && at.clientY >= box.top && at.clientY <= box.bottom
  private def listed(found: js.Any): js.Dynamic                                  = js.Dynamic.global.Array.from(found)
}
