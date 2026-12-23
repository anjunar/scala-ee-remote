package com.anjunar.scalaee.remote.client

import org.scalajs.dom

import scala.scalajs.js

/** The page's document as the server has written it, in `place`, until the page itself takes it over
  * (docs/ARCHITECTURE.md 6.8). It is there to be read at once. What its user does in it that only the page can answer waits
  * here: a click where the page listens, a form that is sent, an island's event, what is entered in a field.
  *
  * What the browser can do without the page it does: follow a link, open a `<details>`, scroll.
  *
  * @param length
  *   the characters that it shows
  * @param language
  *   the one that it is written in
  * @param touched
  *   called when the user is about to do something that the page has to answer, or has done it
  */
private[client] final class Served(val place: dom.Element, val length: Int, val language: String, touched: () => Unit) {
  import Served.*

  private val changed     = new js.Array[dom.Element] // the fields in which the user has entered something
  private val deeds       = new js.Array[Deed]        // in the order in which they happened
  private var isSuspended = false
  private val listeners   = new Listeners

  // A browser that loads a document again puts into its fields what was in them. The page does not know of it: what is to
  // come back its state has.
  private val isAgain = {
    val entries = js.Dynamic.global.performance.getEntriesByType("navigation").asInstanceOf[js.Array[js.Dynamic]]
    entries.length > 0 && entries(0).`type`.asInstanceOf[Any] != "navigate"
  }
  if (isAgain) each(place, Fields)(field => if (isChanged(field.asInstanceOf[js.Dynamic])) reset(field.asInstanceOf[js.Dynamic]))

  // The programs of the islands find what the page has for them, and need not wait for it.
  each(place, s"[$Properties]") { element =>
    val known = propertiesOf(element)
    val names = js.Object.keys(known.asInstanceOf[js.Object])
    var index = 0
    while (index < names.length) {
      element.asInstanceOf[js.Dynamic].updateDynamic(names(index))(known.selectDynamic(names(index)))
      index += 1
    }
  }

  each(place, s"[$Listens]") { element =>
    val names = element.getAttribute(Listens).asInstanceOf[js.Dynamic].split(" ").asInstanceOf[js.Array[String]]
    var index = 0
    while (index < names.length) {
      val name = names(index)
      if (name != "click" && name != "submit" && name != "input" && name != "change") listeners.add(element, name) { event =>
        if (isIsland(element.localName) && (event.target eq element)) {
          val init = js.Dynamic.literal(bubbles = event.bubbles, composed = event.asInstanceOf[js.Dynamic].composed, detail = event.asInstanceOf[js.Dynamic].detail)
          hold(element)(_.dispatchEvent(js.Dynamic.newInstance(js.Dynamic.global.CustomEvent)(name, init).asInstanceOf[dom.Event]))
        } else touched()
      }
      index += 1
    }
  }
  listeners.add(place, "input change") { event =>
    val field = event.target.asInstanceOf[dom.Element]
    if (isField(field)) {
      if (changed.indexOf(field) < 0) changed.push(field)
      touched()
    }
  }
  listeners.add(place, "pointerdown focusin") { event =>
    val target = event.target.asInstanceOf[dom.Element]
    if (isField(target) || isClicked(target.closest(Way))) touched()
  }
  listeners.add(place, "click")(event => click(event.asInstanceOf[dom.MouseEvent]))
  listeners.add(place, "submit") { event =>
    val form = event.target.asInstanceOf[dom.Element]
    if (form.matches(Submitted)) {
      event.preventDefault()
      val button = event.asInstanceOf[js.Dynamic].submitter.asInstanceOf[dom.Element | Null]
      // It is sent once, however often its user asks for it.
      if (!deeds.exists(_.form eq form)) hold(if (button == null) form else button, form) { found =>
        val to = if (button == null) found.asInstanceOf[js.Dynamic] else found.asInstanceOf[js.Dynamic].form
        if (js.typeOf(to) == "object" && to != null) { if (button == null) to.requestSubmit() else to.requestSubmit(found) }
      }
    }
  }

  private def click(event: dom.MouseEvent): Unit = {
    val target = event.target.asInstanceOf[dom.Element]
    val near   = target.closest(Way)
    // Another window or tab gets the document of its own.
    if (isClicked(near) && event.button == 0 && !(event.ctrlKey || event.metaKey || event.shiftKey || event.altKey)) {
      // A field has done already what a click does with it, and would undo it with another one.
      val isInField = target.closest(Chosen) != null
      if (!isInField) event.preventDefault()
      val to = if (isInField) near else target
      if (!to.matches(Chosen)) {
        val init = js.Dynamic.literal(
          bubbles = true, cancelable = true, composed = true, view = dom.window, detail = event.asInstanceOf[js.Dynamic].detail, clientX = event.clientX, clientY = event.clientY
        )
        hold(to)(_.dispatchEvent(js.Dynamic.newInstance(js.Dynamic.global.MouseEvent)("click", init).asInstanceOf[dom.Event]))
      }
    }
  }

  private def hold(target: dom.Element, form: dom.Element | Null = null)(does: dom.Element => Unit): Unit = {
    if (!isSuspended) {
      val deed                    = new Deed(target, new Spot(place, target), form, does)
      val show: js.Function0[Any] = () => if (deeds.indexOf(deed) >= 0) target.setAttribute(Waiting, "")
      deeds.push(deed)
      dom.window.setTimeout(show, ShownAfter)
    }
    touched()
  }

  /** Whether something waits that the user expects an answer to. */
  def isWaiting: Boolean = deeds.length > 0

  /** The user has been told that nobody answers: nothing is to happen later that nobody expects any more. */
  def suspend(): Unit = {
    forget()
    isSuspended = true
  }

  def resume(): Unit = isSuspended = false

  /** What was done so far will not be answered. */
  def forget(): Unit = while (deeds.length > 0) deeds.pop().target.removeAttribute(Waiting)

  /** What the user has entered, also before anybody has listened. */
  def entered: js.Array[Entered] = {
    val found = new js.Array[Entered]
    each(place, Fields)(field => if (changed.indexOf(field) >= 0 || isChanged(field.asInstanceOf[js.Dynamic])) found.push(new Entered(place, field)))
    var index = 0
    while (index < changed.length) {
      if (isIsland(changed(index).localName) && place.contains(changed(index))) found.push(new Entered(place, changed(index)))
      index += 1
    }
    found
  }

  /** The page is there, in `next`: it hears now what was entered. Then the user can go on where they are, before it hears
    * what they have done.
    */
  def give(next: dom.Element, entered: js.Array[Entered], uploads: Uploads)(goOn: => Unit): Unit = {
    val held = deeds.slice(0, deeds.length)
    close()
    var index = 0
    while (index < entered.length) {
      entered(index).give(next, uploads)
      index += 1
    }
    goOn
    index = 0
    while (index < held.length) {
      val found = held(index).in(next)
      if (found != null) held(index).does(found)
      index += 1
    }
  }

  def close(): Unit = {
    forget()
    listeners.close()
  }
}

private[client] object Served {
  final val Mark       = "data-remote-served"
  final val Listens    = "data-remote-on"
  final val Properties = "data-remote-properties"
  final val Waiting    = "data-remote-waiting"

  private final val Submitted = "[data-remote-on~=submit]"
  private final val Clicked   = "[data-remote-on~=click]"

  /** What a click on something meets first: the page, or a link that the browser follows. */
  private final val Way = "a[href],[data-remote-on~=click]"

  private final val Fields = "input,select,textarea"
  private final val Chosen = "label,select,textarea,input:not([type=button],[type=submit],[type=reset],[type=image])"

  /** As in the page itself, in milliseconds. */
  private final val ShownAfter = 100

  /** The document in this element, if the server has written one. */
  def in(host: dom.Element): dom.Element | Null = {
    val first = host.firstElementChild
    if (first != null && first.hasAttribute(Mark)) first else null
  }

  private def isClicked(element: dom.Element | Null): Boolean = element != null && element.matches(Clicked)

  def isIsland(name: String): Boolean = name.indexOf("-") > 0

  private def isField(element: dom.Element): Boolean = element.matches(Fields) || isIsland(element.localName)

  def isTrue(value: js.Any): Boolean = value.asInstanceOf[Any] == true

  private def isFile(field: js.Dynamic): Boolean = field.`type`.asInstanceOf[Any] == "file"

  private def valueOf(field: js.Dynamic): String = {
    val kind = field.`type`.asInstanceOf[Any]
    if (kind == "checkbox" || kind == "radio") "checked" else "value"
  }

  private def isChanged(field: js.Dynamic): Boolean =
    if (field.localName.asInstanceOf[Any] == "select") field.selectedIndex.asInstanceOf[Int] != firstIndex(field)
    else if (isFile(field)) field.files.length.asInstanceOf[Int] > 0
    else if (valueOf(field) == "checked") isTrue(field.checked) != isTrue(field.defaultChecked)
    else field.`type`.asInstanceOf[Any] != "hidden" && field.value.asInstanceOf[Any] != field.defaultValue.asInstanceOf[Any]

  private def reset(field: js.Dynamic): Unit =
    if (field.localName.asInstanceOf[Any] == "select") field.selectedIndex = firstIndex(field)
    else if (isFile(field)) field.value = ""
    else if (valueOf(field) == "checked") field.checked = field.defaultChecked
    else field.value = field.defaultValue

  /** The option that the document has chosen: the last that it says so of, or else the first that can be. */
  private def firstIndex(select: js.Dynamic): Int = {
    val options = select.options
    var chosen  = -1
    var first   = -1
    var index   = 0
    while (index < options.length.asInstanceOf[Int]) {
      val option = options.item(index)
      if (isTrue(option.defaultSelected)) chosen = index
      if (first < 0 && !isTrue(option.disabled)) first = index
      index += 1
    }
    if (chosen >= 0 || isTrue(select.multiple)) chosen else first
  }

  def propertiesOf(element: dom.Element): js.Dynamic = {
    val text = element.getAttribute(Properties)
    (if (text == null) new js.Object else js.JSON.parse(text)).asInstanceOf[js.Dynamic]
  }

  private def each(around: dom.Element, selector: String)(does: dom.Element => Unit): Unit = {
    val found = around.querySelectorAll(selector)
    var index = 0
    while (index < found.length) {
      does(found.item(index).asInstanceOf[dom.Element])
      index += 1
    }
  }

  /** What the user has done that only the page can answer. */
  private final class Deed(val target: dom.Element, spot: Spot, val form: dom.Element | Null, val does: dom.Element => Unit) {
    def in(next: dom.Element): dom.Element | Null = if (next.contains(target)) target else spot.in(next)
  }

  /** What the user has entered in a field, taken before the page touches it. */
  final class Entered(place: dom.Element, val field: dom.Element) {
    private val spot        = new Spot(place, field)
    private val from        = field.asInstanceOf[js.Dynamic]

    /** The property that has it. */
    val name: String = valueOf(from)
    private val now: js.Any = if (isFile(from)) from.files else from.selectDynamic(name)

    /** Puts it into the page's field if that is another one or has lost it, and tells of it as if it had just been typed. */
    def give(next: dom.Element, uploads: Uploads): Unit = {
      val found = if (next.contains(field)) field else spot.in(next)
      if (found != null) {
        val to = found.asInstanceOf[js.Dynamic]
        if (isFile(from)) {
          if (found ne field) to.files = now
          uploads.take(to)
        } else if (!isTrue(to.disabled) && !isTrue(to.readOnly)) {
          if (to.selectDynamic(name).asInstanceOf[Any] != now.asInstanceOf[Any]) to.updateDynamic(name)(now)
          found.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
          val _ = found.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
        }
      }
    }
  }

  /** Where an element is, for the one in its place: it has the same `id`, or is a field of the same `name` and the same
    * one of that name, or is the same way from the top.
    */
  private final class Spot(place: dom.Element, element: dom.Element) {
    private val tag  = element.tagName
    private val id   = element.id
    private val name = element.getAttribute("name")
    private val way  = new js.Array[Int]
    if (id.isEmpty && name == null) {
      var at = element
      while (at ne place) {
        var index    = 0
        var previous = at.previousElementSibling
        while (previous != null) { index += 1; previous = previous.previousElementSibling }
        way.unshift(index)
        at = at.parentNode.asInstanceOf[dom.Element]
      }
    }
    private val number = if (id.isEmpty && name != null) named(place).indexOf(element) else 0

    private def named(place: dom.Element): js.Array[dom.Element] = {
      val found = new js.Array[dom.Element]
      each(place, tag)(one => if (if (id.isEmpty) one.getAttribute("name") == name else one.id == id) found.push(one))
      found
    }

    def in(next: dom.Element): dom.Element | Null =
      if (id.nonEmpty || name != null) {
        val found = named(next)
        if (number >= 0 && number < found.length) found(number) else null
      } else {
        var at: dom.Element | Null = next
        var index                  = 0
        while (at != null && index < way.length) {
          at = at.children.item(way(index))
          index += 1
        }
        if (at != null && at.tagName == tag) at else null
      }
  }
}
