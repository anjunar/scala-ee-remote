package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.{ReadOnlyProperty, Subscription}
import com.anjunar.scalaee.ui.browser.{
  AnchorPlace,
  ElementSize,
  Engine,
  EventRule,
  HostElement,
  HostMutationGuard,
  TextAreaContent,
  TextNode,
  UiEvent,
  Watch
}
import com.anjunar.scalaee.ui.component.HostNode
import com.anjunar.scalaee.ui.html.{HeadEntry, HeadSink}
import com.anjunar.scalaee.ui.ssr.{FewEntries, SsrHostElement, SsrNode, SsrTextNode}

import scala.collection.mutable
import scala.concurrent.{Future, Promise}

// The third backend of the browser's components (16.2): string nodes, which know what a browser shows of them. A node
// has a number once the browser has it; what changes on it from then on is noted, and the tree writes it as one message
// at the end of the turn. A node without a number notes nothing: it is written as it is when the browser gets it.

private[remote] trait RemoteNode extends SsrNode {

  /** What the browser calls this node; 0 while the browser does not have it. */
  private[remote] var number: Int = 0

  /** For the comparison of two orders of children (`RemoteTree`): this node's place in the old one. */
  private[remote] var place: Int = 0

  /** A browser shows the tree and tells what its user does. */
  override def isLive: Boolean = true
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
  private var listeners = Vector.empty[Listener]

  /** What the browser looks after here. */
  private[remote] var watches = List.empty[RemoteWatch]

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

  /** The browser is not told what it has by now. */
  override private[ui] def showsStyle(name: String, value: String): Unit = {
    super.setStyle(name, value)
    if (changes != null) changes.nn.styles -= name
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
    if (isControl && !isDisabled && !property[Any]("readOnly").contains(true)) {
      value match {
        case text: String =>
          textAreaContent match {
            case Some(content: Content)                  => content.typed(text)
            case _ if tagName.equalsIgnoreCase("select") => choose(text)
            case _                                       => values("value") = text
          }
        case truth: Boolean if tagName.equalsIgnoreCase("input") => values("checked") = truth
        case _                                                   => ()
      }
    }

  /** A browser has one of the options. Another one is not from our client, or of options that were there before. */
  private def choose(value: String): Unit = {
    val chosen = options.indexWhere(option => option.optionValue == value && !option.isDisabledOption)
    if (chosen >= 0) {
      values("value") = value
      values("selectedIndex") = chosen
    }
  }

  /** As a browser has it: without a value of its own it is what the option says. */
  private def optionValue: String =
    property[Any]("value").fold(texts.mkString.trim.replaceAll("\\s+", " "))(_.toString)

  private def texts: Iterator[String] = childNodes.iterator.flatMap {
    case inner: RemoteElement => inner.texts
    case text: RemoteText     => Iterator(text.getText)
    case _                    => Iterator.empty
  }

  private def isDisabledOption: Boolean = {
    def isOff(element: RemoteElement): Boolean = element.property[Any]("disabled").contains(true)
    isOff(this) || parentElement.exists { case above: RemoteElement => above.tagName.equalsIgnoreCase("optgroup") && isOff(above); case _ => false }
  }

  private def options: Vector[RemoteElement] = childNodes.iterator.collect { case inner: RemoteElement =>
    if (inner.tagName.equalsIgnoreCase("option")) Vector(inner) else inner.options
  }.flatten.toVector

  /** Whether the browser would keep the user from this element: a message that says otherwise is not from our client. */
  private[remote] def isDisabled: Boolean = {
    def isOff(element: RemoteElement): Boolean =
      (element.isIsland || isOneOf(element.tagName, CanBeDisabled)) && element.property[Any]("disabled").contains(true)
    def isInOffFieldset(element: Option[SsrHostElement]): Boolean = element match {
      case Some(above: RemoteElement) =>
        above.tagName.equalsIgnoreCase("fieldset") && isOff(above) || isInOffFieldset(above.parentElement)
      case _ => false
    }
    isOff(this) || isInOffFieldset(parentElement)
  }

  // ------------------------------------------------------------------------------------------------------- children

  override def insertBefore(child: HostNode, before: Option[HostNode]): Unit = {
    noteChildren()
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

  private[remote] def shownChildren: Array[RemoteNode] = childNodes.iterator.collect { case node: RemoteNode => node }.toArray

  /** Nobody hydrates this tree: its components know where their nodes are. */
  override private[ui] def usesComments: Boolean = false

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

  /** Filled by a program in the browser (16.13): a custom element. It may be a field, and long to write down. So the browser asks it
    * only once a listener's pause is over, or when the user does something else.
    */
  private def isIsland: Boolean                      = tagName.indexOf('-') > 0
  override private[ui] def pacesEvents: Boolean      = isIsland
  private[remote] def isControl: Boolean             = isIsland || isOneOf(tagName, Controls)

  override def on(eventName: String)(handler: UiEvent => Unit): Subscription = on(eventName, EventRule.any)(handler)

  override def on(eventName: String, rule: EventRule | ReadOnlyProperty[EventRule])(handler: UiEvent => Unit): Subscription =
    listen(new Listener(eventName, rule, handler, isAtWindow = false, pacesEvents))

  override def onWindow(eventName: String, rule: EventRule | ReadOnlyProperty[EventRule])(handler: UiEvent => Unit): Subscription = {
    tree.atWindow += this
    listen(new Listener(eventName, rule, handler, isAtWindow = true, pacesEvents))
  }

  private def listen(listener: Listener): Subscription = {
    listeners :+= listener
    noteListeners()
    val changes = listener.rule match {
      case rule: ReadOnlyProperty[?] => rule.onChange((_, _) => noteListeners())
      case _                         => Subscription.empty
    }
    Subscription.onClose {
      changes.close()
      listeners = listeners.filterNot(_ eq listener)
      if (!listeners.exists(_.isAtWindow)) tree.atWindow -= this
      noteListeners()
    }
  }

  private def noteListeners(): Unit = {
    val noted = noting
    if (noted != null) noted.listeners = true
  }

  /** Hands `event` to the listeners that want it: those of this element, or those that it has at the window. */
  private[remote] def fire(event: RemoteUiEvent, isAtWindow: Boolean): Unit = {
    event.reach(this, isAtWindow)
    listeners.foreach { listener =>
      if (listener.eventName == event.name && listener.isAtWindow == isAtWindow) {
        val rule = listener.current
        if (!rule.isOneAtATime || !event.isBusy) rule.at(this)(event)(listener.handler)
      }
    }
  }

  /** What an event says of the element that listens to it. */
  private[remote] def fieldValue: String = property[Any]("value") match {
    case Some(text: String) if isControl => text
    case _                               => ""
  }

  // ------------------------------------------------------------------------------------- what only a browser knows and can

  override def focus(): Unit                                = tree.command("f", this)
  override def selectText(): Unit                           = tree.command("f", this, ",1")
  override def reveal(): Unit                               = tree.command("v", this)
  override private[ui] def scrollTopTo(top: Double): Unit   = tree.command("m", this, s",$top,null")
  override private[ui] def scrollLeftTo(left: Double): Unit = tree.command("m", this, s",null,$left")
  override private[ui] def scrollTopTo(inner: HostElement): Unit = inner match {
    case inner: RemoteElement => tree.command("v", inner, s",$number")
    case _                    => ()
  }

  override def onSize(handler: ElementSize => Unit): Subscription  = watch(Watch.Size, Nil, Nil)(told => handler(sizeOf(told)))
  override def onVisible(handler: Boolean => Unit): Subscription   = watch(Watch.Visible, Nil, Nil)(told => handler(told(0) == 1))
  override def measure(): Future[ElementSize]                      = {
    val answer = Promise[ElementSize]()
    ask(Watch.Size, Nil) { told => val _ = answer.trySuccess(sizeOf(told)) }
    answer.future
  }
  private def sizeOf(told: Vector[Double]): ElementSize = new ElementSize(told(0), told(1), told(2), told(3))

  override private[ui] def watch(kind: Int, others: List[HostElement], numbers: List[Double])(report: Vector[Double] => Unit): Subscription =
    kind match {
      case Watch.Anchor => stayAt(others.head, AnchorPlace.of(numbers), report)
      case _            => tree.watch(kind, this :: others.collect { case element: RemoteElement => element }, numbers, report)
    }

  override private[ui] def ask(kind: Int, numbers: List[Double])(answer: Vector[Double] => Unit): Unit = {
    var asked = Subscription.empty
    asked = watch(kind, Nil, numbers) { told =>
      asked.close()
      answer(told)
    }
  }

  /** The place of an overlay in CSS: the browser follows the anchor by itself. How wide the anchor is, it tells. */
  private def stayAt(anchor: HostElement, place: AnchorPlace, report: Vector[Double] => Unit): Subscription = {
    import AnchorPlace.Absent
    if (anchor.style("anchor-name").isEmpty) anchor.setStyle("anchor-name", tree.nextName())
    setStyle("position", "fixed")
    setStyle("position-anchor", anchor.style("anchor-name").get)
    // Within the window's edges, as far as the width is known.
    val margin = s"${place.margin}px"
    val shift  = s"${if (place.alignsEnd) -place.offsetX else place.offsetX}px"
    val (side, other) = if (place.alignsEnd) ("right", "left") else ("left", "right")
    val wanted        = s"calc(anchor($side) + $shift)"
    setStyle(side, if (place.width == Absent) s"max($margin, $wanted)" else s"max($margin, min($wanted, calc(100vw - ${place.width + place.margin}px)))")
    setStyle(other, "auto")
    setStyle("top", s"calc(anchor(bottom) + ${place.offsetY}px)")
    setStyle("bottom", "auto")
    if (place.flips) setStyle("position-try-fallbacks", "flip-block")
    if (place.width == Absent) setStyle("min-width", "anchor-size(width)") else setStyle("width", s"${place.width}px")
    if (place.minWidth != Absent) setStyle("min-width", s"${place.minWidth}px")
    if (place.maxHeight != Absent) setStyle("max-height", s"${place.maxHeight}px")
    if (place.width == Absent) anchor.onSize(size => report(Vector(size.width))) else Subscription.empty
  }

  // -------------------------------------------------------------------------------------------------------- writing

  /** What the browser is to know of the listeners, each as JSON. */
  private[remote] def shownListeners: Vector[String] = listeners.map(_.written).filter(_.nonEmpty).distinct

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

  final class Listener(
      val eventName: String,
      val rule: EventRule | ReadOnlyProperty[EventRule],
      val handler: UiEvent => Unit,
      val isAtWindow: Boolean,
      isPacedThere: Boolean
  ) {

    /** The rule that holds now. A form is sent to the page alone, and once until that has answered. */
    def current: EventRule = {
      val now = EventRule.now(rule)
      if (eventName == "submit") now.prevent.oneAtATime else now
    }

    /** `[name, flags, keys, ignored, pace]`, shorter where the rest is empty, and the name alone where all of it is; nothing at
      * all of a listener that wants nothing. The pause of a debounced one is left to the page, but for an island's: a field hears of what
      * is typed for its model as well, and so the browser tells it anyway.
      */
    def written: String = {
      val now     = current
      val flags   = (if (isPacedThere) now.flags else now.flags & ~EventRule.Debounce) | (if (isAtWindow) AtWindow else 0)
      val hasPace = (flags & (EventRule.Debounce | EventRule.Throttle)) != 0
      val out     = new JsonText
      if (now.isNever) ""
      else if (flags == 0 && now.keys.isEmpty && now.ignored.isEmpty) out.string(eventName).toString
      else {
        out.raw('[').string(eventName).raw(',').number(flags)
        if (now.keys.nonEmpty || now.ignored.nonEmpty || hasPace) {
          out.raw(",[")
          now.keys.zipWithIndex.foreach { (key, i) => if (i > 0) out.raw(','); out.string(key) }
          out.raw(']')
        }
        if (now.ignored.nonEmpty || hasPace) out.raw(',').string(now.ignored)
        if (hasPace) out.raw(',').number(now.pace)
        out.raw(']').toString
      }
    }
  }

  /** Beside the flags of an `EventRule`: the listener is at the window. */
  final val AtWindow = 1 << 20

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

/** Something that the browser looks after at `elements` and tells of, see `Watch`. */
private[remote] final class RemoteWatch(
    val number: Int,
    val kind: Int,
    val elements: List[RemoteElement],
    val numbers: List[Double],
    val report: Vector[Double] => Unit
) {

  /** What the browser calls the elements it looks at; empty while it does not. */
  private[remote] var shownAt = List.empty[Int]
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
