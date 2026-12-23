package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.ui.browser.{Engine, Watch}
import com.anjunar.scalaee.ui.ssr.SsrHostElement

import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer

/** What one browser has of a tree of this server, and the difference to what the tree is by now (16.2, 16.3).
  *
  * Both sides number the nodes in the order in which they are written, so that no message says a new node's number.
  * Nothing here is safe for several threads: everything runs in the tree's turns.
  *
  * @param wake
  *   something has changed that the browser has: called at every change, until the changes are written
  * @param afterTurn
  *   runs a task in a turn of its own, after the current one
  */
private[remote] final class RemoteTree(wake: () => Unit, private[remote] val afterTurn: (() => Unit) => Unit) {

  /** The nameless element that the tree's root is in; the browser's document, or the element the tree is shown in. */
  val root: RemoteElement = new RemoteElement("", this)

  private val known    = mutable.HashMap.empty[Int, RemoteNode]
  private val noted    = ArrayBuffer.empty[RemoteNode]
  private val commands = ArrayBuffer.empty[JsonText => Boolean]
  private var last     = 0

  // What was said of listeners, and in which place: the many rows of a table have the same.
  private val rules    = mutable.HashMap.empty[String, Int]

  private val watches  = mutable.HashMap.empty[Int, RemoteWatch]
  private val unsaid   = mutable.LinkedHashSet.empty[RemoteWatch]
  private var names    = 0

  // The long texts of its fields, as the browser got them with the field or has told them last, and which of them are not its user's.
  private val texts    = mutable.HashMap.empty[Int, String]
  private val fromPage   = mutable.HashSet.empty[Int]

  /** The elements that listen at the browser's window. */
  private[remote] val atWindow = mutable.LinkedHashSet.empty[RemoteElement]

  private[remote] def note(node: RemoteNode): Unit = {
    noted += node
    wake()
  }

  /** What the browser is to do once it shows the changes: `write` appends the operation, or answers that there is none. */
  private def command(write: JsonText => Boolean): Unit = {
    commands += write
    if (last != 0) wake()
  }

  /** The same at an element: nothing if the browser does not have it by then. */
  def command(kind: String, element: RemoteElement, more: => String = ""): Unit =
    command { out =>
      val shown = element.number != 0
      if (shown) out.raw("[\"").raw(kind).raw("\",").number(element.number).raw(more).raw(']')
      shown
    }

  def setCookie(text: String): Unit = command { out => out.raw("[\"c\",").string(text).raw(']'); true }

  def load(address: String): Unit = command { out => out.raw("[\"d\",").string(address).raw(']'); true }

  def pushUrl(url: String): Unit    = command { out => out.raw("[\"u\",").string(url).raw(']'); true }
  def replaceUrl(url: String): Unit = command { out => out.raw("[\"r\",").string(url).raw(']'); true }
  def leaveFor(url: String): Unit   = command { out => out.raw("[\"b\",").string(url).raw(']'); true }

  def scrollTo(fragment: Option[String]): Unit =
    command { out => out.raw("[\"y\",").string(fragment.getOrElse("")).raw(']'); true }

  def element(number: Int): Option[RemoteElement] = known.get(number).collect { case element: RemoteElement => element }

  /** The browser's user has made `told` of a field: a text, a choice, or what is new in a text that was long. Answers `false` where that
    * cannot be. The text of a field that is locked is remembered as well: its browser tells what is new since then. Of what is no field
    * nothing is.
    */
  def typed(number: Int, told: Any): Boolean = element(number).filter(_.isControl).forall { field =>
    val value = told match {
      case part: Edited => texts.get(number).flatMap(part.in)
      case whole        => Some(whole)
    }
    texts.remove(number)
    fromPage -= number
    value.foreach {
      case text: String if text.length >= Edited.LongText => texts(number) = text
      case _                                              => ()
    }
    value.foreach(field.typed)
    value.nonEmpty
  }

  /** How many characters the long texts have altogether that the user has told. */
  def toldAtLength: Long = texts.iterator.map((at, text) => if (fromPage(at)) 0L else text.length.toLong).sum

  /** How many nodes the browser has. */
  def size: Int = known.size

  /** A name for CSS that no other element of the page has. */
  def nextName(): String = { names += 1; s"--ui-$names" }

  /** Whether an element of the page has this id. */
  def hasId(id: String): Boolean = {
    def isIn(element: RemoteElement): Boolean = element.attribute("id").contains(id) || element.shownChildren.exists {
      case inner: RemoteElement => isIn(inner)
      case _                    => false
    }
    isIn(root)
  }

  // ----------------------------------------------------------------------------------------------- what is looked after

  def watch(kind: Int, elements: List[RemoteElement], numbers: List[Double], report: Vector[Double] => Unit): Subscription = {
    names += 1
    val watch = new RemoteWatch(names, kind, elements, numbers, report)
    watches(watch.number) = watch
    elements.foreach(element => element.watches ::= watch)
    settle(watch)
    Subscription.onClose {
      watches.remove(watch.number)
      elements.foreach(element => element.watches = element.watches.filterNot(_ eq watch))
      settle(watch)
    }
  }

  private def settle(watch: RemoteWatch): Unit = {
    unsaid += watch
    if (last != 0) wake()
  }

  /** The browser has looked. */
  def report(number: Int, told: Vector[Double]): Unit =
    watches.get(number).filter(watch => told.length == Watch.results(watch.kind)).foreach(_.report(told))

  /** The watches that began or ended, or whose elements the browser has got or lost: `["w", number, kind, elements..., numbers?]`, or
    * the number alone where there is nothing to look at any more.
    */
  private def writeWatches(out: JsonText, more: Boolean): Boolean = {
    var any = more
    unsaid.foreach { watch =>
      val at = if (watches.contains(watch.number) && watch.elements.forall(_.number != 0)) watch.elements.map(_.number) else Nil
      if (at != watch.shownAt) {
        watch.shownAt = at
        if (any) out.raw(',')
        any = true
        out.raw("[\"w\",").number(watch.number)
        if (at.nonEmpty) (watch.kind :: at).foreach(number => out.raw(',').number(number))
        if (at.nonEmpty && watch.numbers.nonEmpty) out.raw(watch.numbers.map(Engine.number).mkString(",[", ",", "]"))
        out.raw(']')
      }
    }
    unsaid.clear()
    any
  }

  // -------------------------------------------------------------------------------------------------- the whole tree

  /** Appends the whole tree, as a browser gets it that has nothing of it. */
  def writeAll(out: JsonText): Unit = {
    known.valuesIterator.foreach(_.number = 0)
    known.clear()
    noted.foreach {
      case text: RemoteText       => text.isNoted = false
      case element: RemoteElement => element.changes = null
    }
    noted.clear()
    last = 0
    rules.clear()
    texts.clear()
    fromPage.clear()
    watches.valuesIterator.foreach(_.shownAt = Nil)
    number(root)
    writeNodes(root.shownChildren, 0, root.shownChildren.length, out)
  }

  private def number(node: RemoteNode): Unit = {
    last += 1
    node.number = last
    known(last) = node
    lookAgain(node)
  }

  private def lookAgain(node: RemoteNode): Unit = node match {
    case element: RemoteElement => unsaid ++= element.watches
    case _                      => ()
  }

  private def writeNodes(nodes: Array[RemoteNode], from: Int, until: Int, out: JsonText): Unit = {
    out.raw('[')
    var i = from
    while (i < until) {
      if (i > from) out.raw(',')
      write(nodes(i), out)
      i += 1
    }
    out.raw(']')
  }

  /** A node that the browser has is written as its number and moves; any other as it is, and has a number from now on. */
  private def write(node: RemoteNode, out: JsonText): Unit =
    if (node.number != 0) out.number(node.number)
    else {
      number(node)
      node match {
        case text: RemoteText       => out.string(text.getText)
        case element: RemoteElement => writeElement(element, out)
      }
    }

  /** `[tag, attributes, children, styles, properties, listeners]`, shorter where the rest is empty, `0` for a part that
    * is empty before one that is not.
    */
  private def writeElement(element: RemoteElement, out: JsonText): Unit = {
    val attributes = element.attributePairs.toVector
    val children   = element.shownChildren
    val styles     = element.stylePairs.toVector
    val properties = element.shownProperties
    val listeners  = element.shownListeners

    val parts =
      if (listeners.nonEmpty) 5
      else if (properties.nonEmpty) 4
      else if (styles.nonEmpty) 3
      else if (children.nonEmpty) 2
      else if (attributes.nonEmpty) 1
      else 0

    out.raw('[').string(element.tagName)
    if (parts >= 1) { out.raw(','); writePairs(attributes, out) }
    if (parts >= 2) { out.raw(','); if (children.isEmpty) out.raw('0') else writeNodes(children, 0, children.length, out) }
    if (parts >= 3) { out.raw(','); writePairs(styles, out) }
    if (parts >= 4) { out.raw(','); writePairs(properties, out) }
    properties.foreach {
      case ("defaultValue" | "value", text: String) if text.length >= Edited.LongText =>
        texts(element.number) = text
        fromPage += element.number
      case _ => ()
    }
    if (parts >= 5) writeListeners(listeners, out)
    out.raw(']')
  }

  /** `,[listener, ...]`, where one that was said before is the place at which it was, counted from 0. */
  private def writeListeners(listeners: Vector[String], out: JsonText): JsonText = {
    out.raw(",[")
    listeners.zipWithIndex.foreach { (text, i) =>
      if (i > 0) out.raw(',')
      rules.get(text) match {
        case Some(place) => out.number(place)
        case None        =>
          rules(text) = rules.size
          out.raw(text)
      }
    }
    out.raw(']')
  }

  private def writePairs(pairs: Iterable[(String, Any)], out: JsonText): Unit =
    if (pairs.isEmpty) out.raw('0')
    else {
      var first = true
      pairs.foreach { (name, value) =>
        out.raw(if (first) '{' else ',').string(name).raw(':').value(value)
        first = false
      }
      out.raw('}')
    }

  // --------------------------------------------------------------------------------------------------- the difference

  /** Appends the operations that bring the browser from what it has to what the tree is, separated by commas. */
  def writeChanges(out: JsonText): Unit = {
    val all  = noted.toArray
    noted.clear()
    val gone = ArrayBuffer.empty[Int]
    var any  = false

    def operation(kind: String, number: Int): JsonText = {
      if (any) out.raw(',')
      any = true
      out.raw("[\"").raw(kind).raw("\",").number(number)
    }

    all.foreach {
      case element: RemoteElement if element.changes.nn.children != null => forgetGone(element, element.changes.nn.children.nn, gone)
      case _                                                             => ()
    }
    all.foreach {
      case element: RemoteElement if element.number != 0 && element.changes.nn.children != null =>
        writePlacements(element, element.changes.nn.children.nn, operation)
      case _ => ()
    }
    // Last, since a node that moved out of one that is gone is in its new place by then.
    if (gone.nonEmpty) {
      operation("-", gone.head)
      gone.iterator.drop(1).foreach(number => out.raw(',').number(number))
      out.raw(']')
    }
    all.foreach {
      case text: RemoteText =>
        text.isNoted = false
        if (text.number != 0) operation("t", text.number).raw(',').string(text.getText).raw(']')
      case element: RemoteElement =>
        val changes = element.changes.nn
        element.changes = null
        if (element.number != 0) {
          def pairs(kind: String, names: Iterable[String])(value: String => Any): Unit =
            if (names.nonEmpty) {
              operation(kind, element.number).raw(',')
              writePairs(names.map(name => name -> value(name)), out)
              out.raw(']')
            }
          pairs("a", changes.attributes)(name => element.attribute(name).orNull)
          pairs("s", changes.styles)(name => element.style(name).orNull)
          pairs("p", changes.properties)(element.shownProperty)
          if (changes.listeners) writeListeners(element.shownListeners, operation("l", element.number)).raw(']')
        }
    }
    writeCommands(out, any)
  }

  /** What came after the changes; `more` where something is written before it. */
  def writeCommands(out: JsonText, more: Boolean): Unit = {
    var any = writeWatches(out, more)
    val all = commands.toArray
    commands.clear()
    all.foreach { write =>
      val one = new JsonText
      if (write(one)) {
        if (any) out.raw(',')
        any = true
        out.raw(one.toString)
      }
    }
  }

  /** The children of `parent` that are in the tree no more lose their numbers, and all below them. The browser is told of
    * each unless the parent is gone itself.
    */
  private def forgetGone(parent: RemoteElement, before: Array[RemoteNode], gone: ArrayBuffer[Int]): Unit = {
    val shown = isInTree(parent)
    before.foreach { child =>
      if (child.number != 0 && !child.parentElement.contains(parent) && !isInTree(child)) {
        if (shown) gone += child.number
        forget(child)
      }
    }
  }

  private def isInTree(node: RemoteNode): Boolean = {
    if (node eq root) return true
    var current: Option[SsrHostElement] = node.parentElement
    while (current.nonEmpty) {
      if (current.get eq root) return true
      current = current.get.parentElement
    }
    false
  }

  private def forget(node: RemoteNode): Unit = {
    known.remove(node.number)
    texts.remove(node.number)
    fromPage -= node.number
    node.number = 0
    lookAgain(node)
    node match {
      case element: RemoteElement => element.shownChildren.foreach(child => if (child.number != 0) forget(child))
      case _                      => ()
    }
  }

  /** The operations that put `parent`'s children where they belong. As many as possible stay where they are, and with
    * them the focus and what the browser keeps for an element; the others are placed before the next one that stays.
    */
  private def writePlacements(parent: RemoteElement, before: Array[RemoteNode], operation: (String, Int) => JsonText): Unit = {
    var i = 0
    while (i < before.length) {
      if (before(i).number != 0 && before(i).parentElement.contains(parent)) before(i).place = i + 1
      i += 1
    }
    val children = parent.shownChildren
    val stays    = RemoteTree.longestRise(children.map(_.place))
    i = 0
    while (i < before.length) { before(i).place = 0; i += 1 }

    var end = children.length
    while (end > 0) {
      if (stays(end - 1)) end -= 1
      else {
        var start = end - 1
        while (start > 0 && !stays(start - 1)) start -= 1
        val out = operation("+", parent.number).raw(',').number(if (end < children.length) children(end).number else 0).raw(',')
        writeNodes(children, start, end, out)
        out.raw(']')
        end = start
      }
    }
  }
}

/** What is new in a text of which the browser has told before: how much of its beginning and of its end is as it was, and what is between
  * them by now. So a sentence that is typed into a long document is a message of a sentence.
  */
private[remote] final class Edited(start: Int, end: Int, text: String) {
  def in(before: String): Option[String] =
    Option.when(start.toLong + end <= before.length)(before.substring(0, start) + text + before.substring(before.length - end))
}

private[remote] object Edited {

  /** From how many characters on a text is told by what is new in it. The browser's program has the same number. */
  final val LongText = 1024
}

private[remote] object RemoteTree {

  /** Which of `places` belong to a longest rising run of them, in order; those with 0 have no place and never do. */
  def longestRise(places: Array[Int]): Array[Boolean] = {
    val ends     = new Array[Int](places.length)   // ends(k): the index at which a run of k + 1 ends lowest
    val previous = new Array[Int](places.length)
    var length   = 0
    var i        = 0
    while (i < places.length) {
      val place = places(i)
      if (place != 0) {
        var low  = 0
        var high = length
        while (low < high) {
          val middle = (low + high) >>> 1
          if (places(ends(middle)) < place) low = middle + 1 else high = middle
        }
        previous(i) = if (low == 0) -1 else ends(low - 1)
        ends(low) = i
        if (low == length) length += 1
      }
      i += 1
    }
    val result = new Array[Boolean](places.length)
    var at     = if (length == 0) -1 else ends(length - 1)
    while (at >= 0) {
      result(at) = true
      at = previous(at)
    }
    result
  }
}
