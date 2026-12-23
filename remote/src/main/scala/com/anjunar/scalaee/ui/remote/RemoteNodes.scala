package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.ui.browser.{Engine, EventDetails, HostElement, HostMutationGuard, HostView, TextAreaContent, TextNode, UiEvent}
import com.anjunar.scalaee.ui.component.HostNode
import com.anjunar.scalaee.ui.html.{HeadEntry, HeadSink}
import com.anjunar.scalaee.ui.ssr.{FewEntries, SsrCommentNode, SsrHostElement, SsrNode, SsrTextNode}

import scala.collection.mutable

// The third backend of the browser's components (16.2): string nodes, which know what a browser shows of them. A node
// has a number once the browser has it; what changes on it from then on is noted, and the tree writes it as one message
// at the end of the turn. A node without a number notes nothing: it is written as it is when the browser gets it.

private[remote] trait RemoteNode extends SsrNode {

  /** What the browser calls this node; 0 while the browser does not have it. */
  private[remote] var number: Int = 0

  /** For the comparison of two orders of children (`RemoteTree`): this node's place in the old one. */
  private[remote] var place: Int = 0
}

private[remote] final class RemoteText(initial: String, tree: RemoteTree) extends SsrTextNode(initial), RemoteNode {
  private[remote] var isNoted = false

  override def setText(next: String): Unit =
    if (getText != next) {
      super.setText(next)
      if (number != 0 && !isNoted) {
        isNoted = true
        tree.note(this)
      }
    }
}

private[remote] final class RemoteElement(name: String, tree: RemoteTree) extends SsrHostElement(name), RemoteNode {
  import RemoteElement.*

  /** What changed since the last message; `null` where nothing did. */
  private[remote] var changes: Changes | Null = null

  private val values    = new FewEntries[Any]
  private val listeners = new FewEntries[Listeners]

  /** The changes to note something in, or `null` where the browser does not have this element. */
  private def noting: Changes | Null =
    if (number == 0) null
    else {
      if (changes == null) {
        changes = new Changes
        tree.note(this)
      }
      changes
    }

  // ------------------------------------------------------------------------------------------- attributes and values

  override def setAttribute(name: String, value: String): Unit =
    if (!attribute(name).contains(value)) {
      super.setAttribute(name, value)
      val noted = noting
      if (noted != null) noted.attributes += name
    }

  override def removeAttribute(name: String): Unit =
    if (attribute(name).nonEmpty) {
      super.removeAttribute(name)
      val noted = noting
      if (noted != null) noted.attributes += name
    }

  override def setStyle(name: String, value: String): Unit = {
    val before = style(name)
    super.setStyle(name, value)
    if (style(name) != before) noteStyle(name)
  }

  override def removeStyle(name: String): Unit =
    if (style(name).nonEmpty) {
      super.removeStyle(name)
      noteStyle(name)
    }

  private def noteStyle(name: String): Unit = {
    val noted = noting
    if (noted != null) noted.styles += name
  }

  /** As in the browser, a property is not an attribute: it goes to the client as the property it is. */
  override def setProperty(name: String, value: Any): Unit = {
    HostMutationGuard.checkRemoval(this)
    val next = transferable(name, value)
    textAreaContent match {
      case Some(content) if name == "value"    => content.setValue(if (next == null) "" else next.toString)
      case _ if !values.get(name).contains(next) =>
        values(name) = next
        noteProperty(name)
      case _ => ()
    }
  }

  /** The property as set here or as the browser told it; where neither did, what its attribute makes it. */
  override def property[T](name: String): Option[T] = {
    val known: Option[Any] = textAreaContent match {
      case Some(content) if name == "value" => Some(content.value)
      case _                                =>
        values.get(name).orElse(name match {
          case "value"              => attribute("value")
          case "checked"            => Some(attribute("checked").nonEmpty)
          case "disabled"           => Some(attribute("disabled").nonEmpty)
          case "readOnly"           => Some(attribute("readonly").nonEmpty)
          case _                    => None
        })
    }
    known.asInstanceOf[Option[T]]
  }

  private def noteProperty(name: String): Unit = {
    val noted = noting
    if (noted != null) noted.properties += name
  }

  /** What the browser's user made of this control. It is not noted: the browser shows it already. */
  private[remote] def typed(value: Any): Unit =
    if (isOneOf(tagName, Controls) && !isDisabled && !property[Any]("readOnly").contains(true)) {
      value match {
        case text: String =>
          textAreaContent match {
            case Some(content: Content) => content.typed(text)
            case _                      => values("value") = text
          }
        case truth: Boolean if tagName.equalsIgnoreCase("input") => values("checked") = truth
        case _                                                   => ()
      }
    }

  /** Whether the browser would keep the user from this element: a message that says otherwise is not from our client. */
  private[remote] def isDisabled: Boolean = {
    def isOff(element: RemoteElement): Boolean =
      isOneOf(element.tagName, CanBeDisabled) && element.property[Any]("disabled").contains(true)
    def isInOffFieldset(element: Option[SsrHostElement]): Boolean = element match {
      case Some(above: RemoteElement) =>
        above.tagName.equalsIgnoreCase("fieldset") && isOff(above) || isInOffFieldset(above.parentElement)
      case _ => false
    }
    isOff(this) || isInOffFieldset(parentElement)
  }

  // ------------------------------------------------------------------------------------------------------- children

  override def insertBefore(child: HostNode, before: Option[HostNode]): Unit = {
    child match {
      case _: SsrCommentNode => ()
      case _                 => noteChildren()
    }
    super.insertBefore(child, before)
  }

  override def removeChild(child: HostNode): Unit = {
    child match {
      case node: RemoteNode if node.parentElement.contains(this) => noteChildren()
      case _                                                     => ()
    }
    super.removeChild(child)
  }

  override def clearChildren(): Unit = {
    noteChildren()
    super.clearChildren()
  }

  /** Keeps the children as the browser has them, before the first change to them. */
  private def noteChildren(): Unit = {
    val noted = noting
    if (noted != null && noted.children == null) noted.children = shownChildren
  }

  /** The children that a browser gets: the anchors of virtual components are the server's own business. */
  private[remote] def shownChildren: Array[RemoteNode] =
    childNodes.iterator.collect { case node: RemoteNode => node }.toArray

  override private[ui] def newElement(tagName: String): HostElement = new RemoteElement(tagName, tree)
  override private[ui] def newText(text: String): TextNode          = new RemoteText(text, tree)

  override private[ui] def attachTextAreaContent(initial: String, hydrating: Boolean): TextAreaContent = {
    require(tagName.equalsIgnoreCase("textarea"), "Textarea content requires a textarea host.")
    require(childCount == 0, "Textarea content cannot share a host with child components.")
    HostMutationGuard.checkRemoval(this)
    val content = new Content(TextAreaContent.normalize(initial))
    textAreaContent = Some(content)
    content
  }

  override private[ui] def headSink(html: Option[HostElement]): HeadSink = new RemoteHeadSink(this, html, tree)

  private final class Content(initial: String) extends TextAreaContent {
    private var current   = initial
    private var baseline  = initial
    private var isChanged = false

    def value: String        = current
    def defaultValue: String = baseline

    def setValue(value: String): Unit = {
      val next = TextAreaContent.normalize(value)
      if (current != next) {
        HostMutationGuard.checkRemoval(RemoteElement.this)
        current = next
        isChanged = true
        noteProperty("value")
      }
    }

    def setDefaultValue(value: String): Unit = {
      HostMutationGuard.checkRemoval(RemoteElement.this)
      baseline = TextAreaContent.normalize(value)
      noteProperty("defaultValue")
      if (!isChanged && current != baseline) {
        current = baseline
        noteProperty("value")
      }
    }

    def reset(): Unit = setValue(defaultValue)

    def typed(value: String): Unit = {
      current = TextAreaContent.normalize(value)
      isChanged = true
    }
  }

  // --------------------------------------------------------------------------------------------------------- events

  override def on(eventName: String)(handler: UiEvent => Unit): Subscription        = listen(eventName, handler, OnlyTold)
  override def onInstead(eventName: String)(handler: UiEvent => Unit): Subscription = listen(eventName, handler, Instead)
  override private[ui] def onFollow(handler: UiEvent => Unit): Subscription         = listen("click", handler, Follow)

  override def onKeys(keys: Seq[String])(handler: UiEvent => Unit): Subscription =
    listen("keydown", event => if (EventDetails.isOneOf(keys, event.details)) handler(event), Instead, keys)

  private def listen(eventName: String, handler: UiEvent => Unit, kind: Char, keys: Seq[String] = Nil): Subscription = {
    require(eventName.nonEmpty && eventName.forall(c => c > ' ' && c != Instead && c != Follow && c != OnlyKeys), "not an event's name")
    require(keys.forall(key => key.nonEmpty && key.forall(_ > ' ')), "not a key's name")
    val entry = new Listener(handler, kind, keys)
    listeners.getOrElseUpdate(eventName, new Listeners(1)) += entry
    noteListeners()
    Subscription.onClose {
      listeners.get(eventName).foreach { all =>
        all -= entry
        if (all.isEmpty) listeners.remove(eventName)
        noteListeners()
      }
    }
  }

  private def noteListeners(): Unit = {
    val noted = noting
    if (noted != null) noted.listeners = true
  }

  private[remote] def listensTo(eventName: String): Boolean = listeners.contains(eventName)

  private[remote] def fire(eventName: String, event: UiEvent): Unit =
    listeners.get(eventName).foreach(_.toArray.foreach(_.handler(event)))

  override private[ui] def onKeydown(keys: Seq[String], onlyHere: Boolean)(handler: UiEvent => Unit): Subscription =
    listen(
      "keydown",
      event => if (EventDetails.isOneOf(keys, event.details) && (!onlyHere || event.pathTo(this).exists(_.isEmpty))) handler(event),
      Instead,
      if (onlyHere) keys.map(key => s"$OnlyHere$key") else keys
    )

  override def focus(): Unit                                = tree.focus(this, isInPlace = false, isChosen = false)
  override private[ui] def focusInPlace(isChosen: Boolean): Unit = tree.focus(this, isInPlace = true, isChosen)

  // ---------------------------------------------------------------------------------------------- sizes and positions

  private var measures: Measures | Null = null

  private def measured: Measures = {
    if (measures == null) measures = new Measures(this, tree)
    measures.nn
  }

  override private[ui] def view: Option[HostView] = Some(measured)

  override private[ui] def onResize(changed: () => Unit): Subscription = listen(Size, _ => changed(), OnlyTold)

  override private[ui] def onFrame(task: () => Unit): Subscription = {
    var isOff = false
    tree.afterTurn(() => if (!isOff) task())
    Subscription.onClose { isOff = true }
  }

  override private[ui] def tellScrollLeft(): Unit = { val _ = listen(ScrolledLeft, _ => (), OnlyTold) }

  /** The size the browser found, if it was asked for it. */
  private[remote] def resized(size: BrowserSize): Boolean = {
    val isAsked = listensTo(Size)
    if (isAsked) measured.resized(size)
    isAsked
  }

  private[remote] def scrolled(details: EventDetails): Unit =
    if (listensTo("scroll")) measured.scrolled(details.scrollTop, details.scrollLeft)

  // -------------------------------------------------------------------------------------------------------- writing

  /** The events' names with what the browser does about each, `click/ submit! input`. Where only some keys matter, or
    * only some are taken from the browser, they come after the name, with a tab before each.
    */
  private[remote] def listenerNames: String =
    listeners.iterator.map { (name, all) =>
      val (forKeys, forAll) = all.partition(_.keys.nonEmpty)
      val mark =
        if (forAll.exists(_.kind == Instead)) Instead
        else if (forAll.exists(_.kind == Follow)) Follow
        else if (forAll.nonEmpty) ""
        else OnlyKeys
      s"$name$mark${forKeys.iterator.flatMap(_.keys).distinct.map(key => s"$KeyBefore$key").mkString}"
    }.mkString(" ")

  /** The properties that a browser's new element does not have by itself, by name. */
  private[remote] def shownProperties: Vector[(String, Any)] = textAreaContent match {
    case Some(content) =>
      val texts = Vector("defaultValue" -> content.defaultValue, "value" -> content.value)
      values.toVector ++ (if (content.value == content.defaultValue) texts.take(1) else texts)
    case None => values.toVector
  }

  private[remote] def shownProperty(name: String): Any = textAreaContent match {
    case Some(content) if name == "value"        => content.value
    case Some(content) if name == "defaultValue" => content.defaultValue
    case _                                       => values.getOrElse(name, null)
  }
}

private[remote] object RemoteElement {

  /** What changed on an element that the browser has. Each is written once, as it is when the message is written. */
  final class Changes {
    /** The children that the browser has; `null` where they are the same. */
    var children: Array[RemoteNode] | Null = null
    var listeners: Boolean                 = false
    val attributes                         = mutable.LinkedHashSet.empty[String]
    val styles                             = mutable.LinkedHashSet.empty[String]
    val properties                         = mutable.LinkedHashSet.empty[String]
  }

  final class Listener(val handler: UiEvent => Unit, val kind: Char, val keys: Seq[String])
  type Listeners = mutable.ArrayBuffer[Listener]

  // How the browser treats a listened event beside telling it: nothing more, its default prevented, a link followed by
  // the application where it leads to a page of its own; or not even told, except for the keys that follow.
  final val OnlyTold  = ' '
  final val Instead   = '!'
  final val Follow    = '/'
  final val OnlyKeys  = '?'
  final val KeyBefore = '\t'
  // Before a key that counts only where the element itself has the focus.
  final val OnlyHere  = '.'

  // What the browser is to do that is no event of its own: to tell the element's size, and to keep in a CSS variable how
  // far the scroller in it is scrolled.
  final val Size         = "#size"
  final val ScrolledLeft = "#left"

  private val Controls      = Array("input", "textarea", "select")
  private val CanBeDisabled = Array("button", "input", "textarea", "select", "option", "optgroup", "fieldset")

  private def isOneOf(tagName: String, names: Array[String]): Boolean = names.exists(_.equalsIgnoreCase(tagName))

  /** A value that a message can carry; the browser's own objects are not on a server. */
  private def transferable(name: String, value: Any): Any = value match {
    case null | _: Boolean | _: String | _: Int | _: Double | _: Long | _: Float | _: Short | _: Byte => value
    case text: CharSequence                                                                          => text.toString
    case other if Engine.isUndefined(other)                                                          => null
    case other                                                                                       =>
      throw new IllegalArgumentException(
        s"The property '$name' of an element that a browser shows takes text, a number or a boolean, not a ${other.getClass.getName}."
      )
  }
}

/** What the browser of `element` told of its size and its scroll position, and where it is to be scrolled. */
private[remote] final class Measures(element: RemoteElement, tree: RemoteTree) extends HostView {
  private var size     = BrowserSize.none
  private var top      = 0.0
  private var left     = 0.0

  // What the browser is to do about it at the end of the turn: to scroll there, or down by that much.
  private var isQueued              = false
  private var nextTop: Option[Any]  = None
  private var nextLeft: Option[Any] = None
  private var further               = 0.0

  def clientWidth: Double  = size.clientWidth
  def clientHeight: Double = size.clientHeight
  def offsetHeight: Double = math.rint(size.height)
  def exactHeight: Double  = size.height
  def scrollTop: Double    = top
  def scrollLeft: Double   = left

  def resized(size: BrowserSize): Unit = this.size = size

  def scrolled(top: Double, left: Double): Unit = {
    this.top = position(top)
    this.left = position(left)
  }

  def scrollTop_=(value: Double): Unit = {
    val next = position(value)
    if (next != top || further != 0) {
      top = next
      nextTop = Some(next)
      further = 0
      queue()
    }
  }

  def scrollLeft_=(value: Double): Unit = {
    val next = position(value)
    if (next != left) {
      left = next
      nextLeft = Some(next)
      queue()
    }
  }

  def keepPlace(position: Double, change: Double): Unit = {
    top = this.position(position)
    if (nextTop.nonEmpty) nextTop = Some(top) else further += change
    queue()
  }

  private def position(value: Double): Double = if (value > 0) math.min(value, 1e9) else 0

  private def queue(): Unit =
    if (!isQueued) {
      isQueued = true
      tree.scroll(element) { () =>
        val out = new JsonText().value(nextTop.orNull).raw(',').value(nextLeft.orNull)
        if (further != 0) out.raw(',').value(further)
        isQueued = false
        nextTop = None
        nextLeft = None
        further = 0
        out.toString
      }
    }
}

/** An element's room for its content and its height with borders, as a browser tells them, in pixels. */
private[remote] final class BrowserSize private (val clientWidth: Double, val clientHeight: Double, val height: Double)

private[remote] object BrowserSize {
  val none: BrowserSize = new BrowserSize(0, 0, 0)

  /** A page makes as many rows as fit into what it is told: no more than a wall of screens has. */
  private val MostPixels = 10_000.0

  def of(clientWidth: Double, clientHeight: Double, height: Double): BrowserSize =
    new BrowserSize(within(clientWidth), within(clientHeight), within(height))

  private def within(value: Double): Double = if (value > 0) math.min(value, MostPixels) else 0
}

/** The document head of a living tree, by the entries' keys as the browser's (`BrowserHeadSink`): an element whose entry
  * changed is changed, and not made anew, or a style sheet would be loaded again for a new title.
  */
private[remote] final class RemoteHeadSink(head: RemoteElement, html: Option[HostElement], tree: RemoteTree) extends HeadSink {
  private val shown         = mutable.LinkedHashMap.empty[String, RemoteElement]
  private val ownAttributes = mutable.Set.empty[String]

  def update(entries: Seq[HeadEntry], htmlAttributes: Seq[(String, String)]): Unit = {
    val wanted = entries.iterator.map(_.key).toSet
    shown.keysIterator.filterNot(wanted).toVector.foreach(key => shown.remove(key).foreach(head.removeChild))

    entries.foreach { entry =>
      shown.get(entry.key).filter(_.tagName == entry.tagName) match {
        case Some(element) => write(element, entry)
        case None          =>
          shown.remove(entry.key).foreach(head.removeChild)
          val element = new RemoteElement(entry.tagName, tree)
          write(element, entry)
          head.insertBefore(element, None)
          shown(entry.key) = element
      }
    }

    html.foreach { element =>
      val next = htmlAttributes.map(_._1).toSet
      ownAttributes.diff(next).foreach(element.removeAttribute)
      ownAttributes.clear()
      htmlAttributes.foreach { (name, value) =>
        element.setAttribute(name, value)
        ownAttributes += name
      }
    }
  }

  private def write(element: RemoteElement, entry: HeadEntry): Unit = {
    val wanted = entry.attributes.toMap + (HeadSink.Marker -> entry.key)
    element.attributePairs.map(_._1).filterNot(wanted.contains).toVector.foreach(element.removeAttribute)
    element.setAttribute(HeadSink.Marker, entry.key)
    entry.attributes.foreach(element.setAttribute)

    (element.shownChildren.headOption, entry.text) match {
      case (Some(text: RemoteText), Some(value)) => text.setText(value)
      case (Some(node), None)                    => element.removeChild(node)
      case (_, Some(value))                      => element.insertBefore(new RemoteText(value, tree), None)
      case _                                     => ()
    }
  }
}
