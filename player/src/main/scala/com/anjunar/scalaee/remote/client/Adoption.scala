package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.remote.client.Served.{Entered, isIsland}
import com.anjunar.scalaee.ui.remote.LivePageView
import org.scalajs.dom

import scala.scalajs.js

/** The page takes over its document (docs/ARCHITECTURE.md 6.8): its first batch, which says all of its elements, is played
  * on those that the browser shows already. What is the same stays as it is, so that nothing is loaded again and nobody
  * loses the focus, a selection or the word that they are just typing; what is different is corrected.
  *
  * The view of Scala EE UI 1.2 makes its nodes with the document of the element that it shows the page in, and puts each at
  * the end of its parent. So the document's nodes are put in order here first, and then the view gets them, one after the
  * other, in place of new ones, and finds each at the end already. That belongs into the view itself, with a later version
  * of Scala EE UI.
  */
private[client] final class Adoption(place: dom.Element, batch: String, entered: js.Array[Entered]) {
  import Adoption.*

  private val said  = js.JSON.parse(batch).asInstanceOf[Values]
  private val nodes = new Values             // what the batch puts into the page, one after the other
  private val taken = new js.Array[dom.Node] // the nodes for it, in the order in which the view asks for them
  private var isAll = said(0).asInstanceOf[Any] == 1 // whether it is the first batch, and builds the page as one does

  each(said, 2) { value =>
    val operation = value.asInstanceOf[Values]
    if (operation(0).asInstanceOf[Any] == Insert) {
      if (operation(1).asInstanceOf[Any] != Root || operation(2).asInstanceOf[Any] != 0) isAll = false
      each(operation, 3)(node => if (js.Array.isArray(node)) nodes.push(node) else isAll = false)
    }
  }

  /** Whether the page shows enough to take the place of a document with so many characters. */
  def fits(length: Int): Boolean = isAll && textOf(nodes, 0) * 2 >= length

  /** Shows the batch in `view`, whose place is the document's. */
  def play(view: LivePageView): Unit = {
    order(place, nodes, 0)
    // The user is in the document already, and where they are they stay: the page's first scrolling does not count, nor
    // does the field that it wants the focus in if they have chosen another.
    val active = dom.document.activeElement
    val isUsed = active != null && place.contains(active)
    val shown  = said.filter { value =>
      val operation = value.asInstanceOf[Values]
      !js.Array.isArray(value) || operation(0).asInstanceOf[Any] != Scroll &&
        !(isUsed && operation(0).asInstanceOf[Any] == Command && (operation(2).asInstanceOf[Any] == Focus || operation(2).asInstanceOf[Any] == SelectText))
    }
    var next                              = 0
    val hand: js.Function1[Any, dom.Node] = _ => { next += 1; taken(next - 1) }
    try {
      define(place, "ownerDocument", js.Dynamic.literal(value = js.Dynamic.literal(createElement = hand, createTextNode = hand, createComment = hand)))
      each(taken, 0)(node => define(node, "nextSibling", js.Dynamic.literal(value = null.asInstanceOf[js.Any])))
      each(entered, 0)(cover)
      view.receive(js.JSON.stringify(shown))
    } finally {
      js.special.delete(place, "ownerDocument")
      each(taken, 0)(node => js.special.delete(node, "nextSibling"))
      each(entered, 0)(entry => js.special.delete(entry.field, entry.name))
    }
  }

  /** What the page says of a field in which the user has entered something it learns to be over right away: the field keeps
    * what it holds, and the view what the page has said.
    */
  private def cover(entry: Entered): Unit = {
    var held: js.Any                    = if (entry.name == "checked") false else ""
    val get: js.Function0[js.Any]       = () => held
    val set: js.Function1[js.Any, Unit] = value => held = value
    define(entry.field, entry.name, js.Dynamic.literal(get = get, set = set))
  }

  // --- the document's nodes in the page's order ---------------------------------------------------------------------------

  /** Makes the children of `parent` what `wanted` says from `from` on: of those that it has, and of new ones. */
  private def order(parent: dom.Element, wanted: Values, from: Int): Unit = {
    var next: dom.Node | Null = parent.firstChild

    def pass(): Unit = {
      val over = next.nn
      next = over.nextSibling
      val _ = parent.removeChild(over)
    }

    each(wanted, from) { value =>
      val node = value.asInstanceOf[Values]
      // All that a document has is one between two texts.
      while (next != null && next.nn.nodeType == dom.Node.COMMENT_NODE) pass()
      var found = next
      while (found != null && !isLike(found, node)) found = if (isText(node)) null else found.nextSibling
      if (found == null) { val _ = parent.insertBefore(make(node), next.asInstanceOf[dom.Node]) }
      else {
        while (next ne found) pass()
        next = found.nextSibling
        taken.push(found)
        if (isText(node)) { if (found.textContent != node(2).asInstanceOf[String]) found.textContent = node(2).asInstanceOf[String] }
        else correct(found.asInstanceOf[dom.Element], node)
      }
    }
    while (next != null) pass()
  }

  /** Whether the page's node can be this one. A field stays the same one, of the same kind. */
  private def isLike(node: dom.Node, wanted: Values): Boolean =
    if (isText(wanted)) node.nodeType == dom.Node.TEXT_NODE
    else node.nodeType == dom.Node.ELEMENT_NODE && {
      val element = node.asInstanceOf[dom.Element]
      element.localName.asInstanceOf[Any] == wanted(1).asInstanceOf[Any] && same(element, wanted, "id") && same(element, wanted, "name") && same(element, wanted, "type")
    }

  private def same(element: dom.Element, wanted: Values, name: String): Boolean = {
    val value = valueIn(wanted, Attributes, name)
    (if (js.isUndefined(value)) null else value.asInstanceOf[Any]) == element.getAttribute(name)
  }

  /** A node that the document does not have, with all that an island's program looks for when it begins. */
  private def make(node: Values): dom.Node = node(1).asInstanceOf[Any] match {
    case tag: String =>
      val element = dom.document.createElement(tag)
      taken.push(element)
      eachIn(node, Attributes)((name, value) => if (name != "style") element.setAttribute(name, value.asInstanceOf[String]))
      if (isIsland(tag)) eachIn(node, Properties)((name, value) => element.asInstanceOf[js.Dynamic].updateDynamic(name)(value))
      each(node, Children) { child => val _ = element.appendChild(make(child.asInstanceOf[Values])) }
      element
    case kind =>
      val text = node(2).asInstanceOf[String]
      val made = if (isText(node)) dom.document.createTextNode(text) else dom.document.createComment(text)
      taken.push(made)
      made
  }

  private def correct(element: dom.Element, wanted: Values): Unit = {
    val name  = element.localName
    val field = element.asInstanceOf[js.Dynamic]
    val isOwn = isIsland(name)
    if (isOwn) known(element, wanted)
    // From here on a field holds what it holds, whatever becomes of the attributes that said it at first.
    if ((name == "input" || name == "textarea") && field.value.asInstanceOf[Any] == field.defaultValue.asInstanceOf[Any]) field.value = field.value
    if (name == "input" && field.checked.asInstanceOf[Any] == field.defaultChecked.asInstanceOf[Any]) field.checked = field.checked
    val chosen = if (name == "select") field.selectedIndex.asInstanceOf[Int] else -1

    each(field.getAttributeNames().asInstanceOf[js.Array[String]], 0) { attribute =>
      if (js.isUndefined(valueIn(wanted, Attributes, attribute))) {
        // What an island's program has set is its own, what the user has opened stays open, and what the page says as a
        // property it says later.
        val isLeft = !attribute.startsWith("data-remote-") && (isOwn || attribute == "open" || isProperty(wanted, attribute))
        if (!isLeft) element.removeAttribute(attribute)
      }
    }
    // What is in an island is its program's, and the text of a `<textarea>` one of its properties.
    if (!isOwn && (name != "textarea" || js.isUndefined(valueIn(wanted, Properties, "defaultValue")))) order(element, wanted, Children)
    if (name == "select" && field.selectedIndex.asInstanceOf[Int] != chosen) field.selectedIndex = chosen
  }

  /** An island has got its properties from the document already. Its program may begin anew with the same once more. */
  private def known(element: dom.Element, wanted: Values): Unit = {
    val known = Served.propertiesOf(element)
    val left  = new Values
    eachIn(wanted, Properties)((name, value) => if (known.selectDynamic(name).asInstanceOf[Any] != value.asInstanceOf[Any]) left.push(name, value))
    if (wanted.length > Properties) wanted(Properties) = left
  }
}

private object Adoption {
  private type Values = js.Array[js.Any]

  // What a batch has (`Protocol` of Scala EE UI). Both ends say the version of it before there is one.
  private final val Insert     = 0
  private final val Scroll     = 12
  private final val Command    = 17
  private final val Focus      = 1
  private final val SelectText = 2
  private final val Root       = 1

  // The places in an element of a batch.
  private final val Attributes = 2
  private final val Properties = 3
  private final val Children   = 6

  private def isText(node: Values): Boolean = node(1).asInstanceOf[Any] == 0

  private def each[A](list: js.Array[A], from: Int)(does: A => Unit): Unit = {
    var index = from
    while (index < list.length) {
      does(list(index))
      index += 1
    }
  }

  /** Names and values, one after the other in one list, or no list if there are none. */
  private def eachIn(node: Values, at: Int)(does: (String, js.Any) => Unit): Unit =
    if (node.length > at && js.Array.isArray(node(at))) {
      val list  = node(at).asInstanceOf[Values]
      var index = 0
      while (index < list.length) {
        does(list(index).asInstanceOf[String], list(index + 1))
        index += 2
      }
    }

  private def valueIn(node: Values, at: Int, name: String): js.Any = {
    var found: js.Any = js.undefined
    eachIn(node, at)((known, value) => if (known == name) found = value)
    found
  }

  /** Whether the page says as a property what this attribute has. Not what a field holds: its attribute says only what that
    * was at first.
    */
  private def isProperty(node: Values, attribute: String): Boolean = attribute != "value" && attribute != "checked" && attribute != "selected" && {
    var isThere = false
    eachIn(node, Properties)((name, _) => if (name.toLowerCase == attribute) isThere = true)
    isThere
  }

  private def textOf(nodes: Values, from: Int): Int = {
    var length = 0
    each(nodes, from) { value =>
      val node = value.asInstanceOf[Values]
      if (js.Array.isArray(value)) length += (if (isText(node)) node(2).asInstanceOf[String].length else if (js.typeOf(node(1)) == "string") textOf(node, Children) else 0)
    }
    length
  }

  private def define(on: js.Object, name: String, descriptor: js.Dynamic): Unit = {
    descriptor.configurable = true
    val _ = js.Dynamic.global.Object.defineProperty(on, name, descriptor)
  }
}
