package com.anjunar.scalaee.ui.document

import com.anjunar.scalaee.property.{ReadOnlyProperty, Subscription}
import com.anjunar.scalaee.ui.browser.{
  CommentNode,
  EventRule,
  HostChecks,
  HostElement,
  HostMutationGuard,
  HtmlNode,
  HtmlText,
  TextAreaContent,
  TextNode,
  UiEvent,
  VoidElements
}
import com.anjunar.scalaee.ui.component.HostNode
import com.anjunar.scalaee.ui.html.HeadSink

import java.util
import scala.collection.mutable

// The nodes of a page that is written once, as the document its browser gets before the page itself (docs/ARCHITECTURE.md
// 4.5). They stand beside the string backend of `scala-ee-ui-ssr`, which writes for a hydration: here nobody claims the
// nodes, so that there are no comments around what is virtual, and what the page says besides the markup is written down
// for the player: which elements it listens to, and the properties of an island.

/** A node of the document. */
private[ui] sealed trait DocumentNode extends HtmlNode {
  private[document] var parentElement: DocumentElement | Null = null

  final def underlying: Any    = this
  final def isBrowser: Boolean = false

  private[ui] final def containsNode(inner: HtmlNode): Boolean = {
    var current: DocumentNode | Null = inner match {
      case node: DocumentNode => node
      case _                  => null
    }
    while (current != null && !(current eq this)) current = current.parentElement
    current != null
  }

  final def renderHtml(): String = {
    val out = new DocumentWriter
    write(out)
    out.html
  }

  private[document] def write(out: DocumentWriter): Unit
}

private[ui] final class DocumentText(private var value: String) extends TextNode, DocumentNode {
  def getText: String             = value
  def setText(next: String): Unit = if (value != next) {
    HostMutationGuard.checkWrite(this)
    value = next
  }

  private[document] def write(out: DocumentWriter): Unit = out.text(value)
}

/** Nobody reads it. */
private[ui] final class DocumentComment(val text: String) extends CommentNode, DocumentNode {
  private[document] def write(out: DocumentWriter): Unit = ()
}

private[ui] final class DocumentElement(val tagName: String) extends HostElement, DocumentNode {
  // The container of the page has no name and is not written.
  if (tagName.nonEmpty) HostChecks.tagName(tagName)

  private val attributes                       = new util.LinkedHashMap[String, String](4)
  private var properties                       = Map.empty[String, Any]
  private var styles                           = Vector.empty[(String, String)]
  private val children                         = new mutable.ArrayBuffer[DocumentNode](2)
  private var listeners                        = List.empty[DocumentElement.Listening]
  private var content: DocumentTextArea | Null = null

  def setAttribute(name: String, value: String): Unit = {
    HostChecks.attributeName(name)
    HostMutationGuard.checkWrite(this)
    val _ = attributes.put(name, if (value == null) "null" else value)
  }

  def removeAttribute(name: String): Unit = {
    HostMutationGuard.checkWrite(this)
    val _ = attributes.remove(name)
  }

  def attribute(name: String): Option[String] = Option(attributes.get(name))

  def setProperty(name: String, value: Any): Unit = {
    HostMutationGuard.checkRemoval(this)
    properties = if (value == null) properties.removed(name) else properties.updated(name, value)
  }

  def property[T](name: String): Option[T] = properties.get(name).asInstanceOf[Option[T]]

  /** As `style.setProperty`: a name or a value that is not one declaration's is ignored, and what was set stays. */
  def setStyle(name: String, value: String): Unit =
    if (value != null) {
      HostMutationGuard.checkWrite(this)
      if (HostChecks.isStyleName(name) && HostChecks.isStyleValue(value)) {
        val index = styles.indexWhere(_._1 == name)
        styles = if (index < 0) styles :+ (name -> value) else styles.updated(index, name -> value)
      }
    }

  def removeStyle(name: String): Unit = {
    HostMutationGuard.checkWrite(this)
    styles = styles.filterNot(_._1 == name)
  }

  def style(name: String): Option[String] = styles.find(_._1 == name).map(_._2)

  def setClassNames(names: Seq[String]): Unit =
    if (names.isEmpty) removeAttribute("class") else setAttribute("class", names.mkString(" "))

  // --- children ---------------------------------------------------------------------------------------------------------

  // From the end: the kernel appends, or inserts before something that is near it.
  private def indexOf(node: HostNode): Int = children.lastIndexWhere(_ eq node)

  def insertChild(index: Int, child: HostNode): Unit = insertBefore(child, children.lift(index))

  def insertBefore(child: HostNode, before: Option[HostNode]): Unit = {
    require(content == null, "Textarea content does not accept child components.")
    require(before.forall(indexOf(_) >= 0), "Insertion anchor does not belong to this host.")
    if (!before.contains(child)) {
      val node = child match {
        case node: DocumentNode => node
        case _                  => throw new IllegalArgumentException("A document's element takes a document's nodes.")
      }
      require(!node.containsNode(this), "Cannot insert a host into its own subtree.")
      HostMutationGuard.checkInsertion(this, node)
      if (node.parentElement != null) node.parentElement.nn.take(node)
      if (before.isEmpty) children += node else children.insert(indexOf(before.get), node)
      node.parentElement = this
    }
  }

  def removeChild(child: HostNode): Unit = child match {
    case node: DocumentNode if node.parentElement eq this =>
      HostMutationGuard.checkWrite(this)
      HostMutationGuard.checkRemoval(node)
      take(node)
    case _ => ()
  }

  private def take(node: DocumentNode): Unit = {
    children.remove(indexOf(node))
    node.parentElement = null
  }

  def clearChildren(): Unit = {
    HostMutationGuard.checkRemoval(this)
    children.foreach(_.parentElement = null)
    children.clear()
  }

  def childCount: Int = children.length

  private[ui] def newElement(tagName: String): HostElement = new DocumentElement(tagName)
  private[ui] def newText(text: String): TextNode          = new DocumentText(text)
  private[ui] def newComment(text: String): CommentNode    = new DocumentComment(text)
  override private[ui] def usesComments: Boolean           = false

  private[ui] def attachTextAreaContent(initial: String, hydrating: Boolean): TextAreaContent = {
    require(tagName.equalsIgnoreCase("textarea"), "Textarea content requires a textarea host.")
    require(children.isEmpty, "Textarea content cannot share a host with child components.")
    val made = new DocumentTextArea(TextAreaContent.normalize(initial))
    content = made
    made
  }

  /** The head is a registry of the page's, which the document is written from. */
  private[ui] def headSink(html: Option[HostElement]): HeadSink = HeadSink.Discarding

  // --- events -----------------------------------------------------------------------------------------------------------

  // No handler runs: nobody can use the document. That the page listens is what the player has to know.

  override def on(eventName: String)(handler: UiEvent => Unit): Subscription = on(eventName, EventRule.any)(handler)

  override def on(eventName: String, rule: EventRule | ReadOnlyProperty[EventRule])(handler: UiEvent => Unit): Subscription = {
    val listening = new DocumentElement.Listening(eventName, rule)
    listeners ::= listening
    Subscription.onClose { listeners = listeners.filterNot(_ eq listening) }
  }

  // --- writing ----------------------------------------------------------------------------------------------------------

  private[document] def writeChildren(out: DocumentWriter): Unit = children.foreach(_.write(out))

  private[document] def write(out: DocumentWriter): Unit = {
    val shown = markup(out)
    out.open(tagName)
    shown.forEach((name, value) => out.attribute(name, value))
    if (styles.nonEmpty) out.styles(styles)
    val events = heard
    if (events.nonEmpty) out.attribute(DocumentWriter.Listens, events.mkString(" "))
    val more   = said
    if (more.nonEmpty) out.attribute(DocumentWriter.Properties, DocumentWriter.json(more))
    out.endOfTag()
    if (VoidElements.contains(tagName)) {
      if (children.nonEmpty) throw new IllegalStateException(s"<$tagName> is a void element and cannot have children, but ${children.length} were mounted below it.")
    } else {
      if (content != null) out.content(content.nn.value)
      else if (children.isEmpty) properties.get("textContent").foreach(text => out.text(text.toString))
      else if (tagName == "select") out.choosing(chosen)(writeChildren(out))
      else writeChildren(out)
      out.close(tagName)
    }
  }

  /** The attributes, with those that say what a property of the page's says: a property wins, as in the browser. */
  private def markup(out: DocumentWriter): util.Map[String, String] = {
    val isChosen = if (tagName == "option") out.isChosen(this) else None
    val all      = if (isIsland || properties.isEmpty && !needsMethod && isChosen.isEmpty) attributes else new util.LinkedHashMap(attributes)
    if (!isIsland) properties.foreach { (name, value) =>
      DocumentElement.reflected.get(name).foreach { attribute =>
        if (tagName != "select" || attribute != "value") value match {
          case false => all.remove(attribute)
          case true  => all.put(attribute, "")
          case other => all.put(attribute, DocumentWriter.plain(other))
        }
      }
    }
    // A form that the page takes itself has nowhere to go to: before the player is there the browser would load the page
    // again, with everything that was entered in its address.
    if (needsMethod) all.put("method", "dialog")
    isChosen.foreach(isIt => if (isIt) all.put("selected", "") else all.remove("selected"))
    all
  }

  private def needsMethod: Boolean =
    tagName == "form" && !attributes.containsKey("action") && !attributes.containsKey("method") && listeners.exists(_.event == "submit")

  /** What no attribute says: an island's, above all. */
  private def said: Map[String, Any] =
    if (isIsland) properties else properties.filter((name, _) => !DocumentElement.reflected.contains(name) && !DocumentElement.Written(name))

  private def isIsland: Boolean = tagName.indexOf('-') > 0

  /** The events that the page wants to hear of here. A link of the application's own router needs no page to be followed. */
  private def heard: List[String] =
    listeners.reverse.filter { listening =>
      val rule = EventRule.now(listening.rule)
      !rule.isNever && !rule.has(EventRule.OnAppLink)
    }.map(_.event).distinct

  // --- a select ---------------------------------------------------------------------------------------------------------

  /** The option that the page has chosen, if it says so at the select and not at the option. */
  private def chosen: DocumentElement | Null =
    properties.get("value") match {
      case Some(value: String) => options.find(_.optionValue == value).orNull
      case _                   =>
        properties.get("selectedIndex") match {
          case Some(index: Int)    => options.lift(index).orNull
          case Some(index: Double) => options.lift(index.toInt).orNull
          case _                   => null
        }
    }

  private def elements: Seq[DocumentElement] = children.toSeq.collect { case element: DocumentElement => element }

  private def options: Seq[DocumentElement] =
    elements.flatMap(child => if (child.tagName == "optgroup") child.elements else Seq(child)).filter(_.tagName == "option")

  /** Without a value of its own its text, with the spaces a reader sees. */
  private def optionValue: String =
    properties.get("value").map(_.toString).orElse(attribute("value")).getOrElse {
      children.collect { case text: DocumentText => text.getText }.mkString.trim.split("[ \t\n\f\r]+").mkString(" ")
    }
}

private object DocumentElement {
  final class Listening(val event: String, val rule: EventRule | ReadOnlyProperty[EventRule])

  /** The DOM's properties that an attribute stands for. */
  val reflected: Map[String, String] =
    Map(
      "value"     -> "value", "defaultValue" -> "value", "checked"  -> "checked", "defaultChecked" -> "checked", "selected"     -> "selected", "disabled" -> "disabled",
      "readOnly"  -> "readonly", "required"  -> "required", "multiple" -> "multiple", "open"       -> "open", "hidden"          -> "hidden", "className"  -> "class",
      "id"        -> "id", "htmlFor"         -> "for", "tabIndex"   -> "tabindex", "title"         -> "title", "placeholder"    -> "placeholder", "type" -> "type",
      "name"      -> "name", "src"           -> "src", "href"       -> "href", "alt"               -> "alt", "maxLength"        -> "maxlength", "min"    -> "min",
      "max"       -> "max", "step"           -> "step", "lang"      -> "lang", "dir"               -> "dir"
    )

  /** The properties that the content of the element says. */
  val Written: Set[String] = Set("selectedIndex", "textContent")
}

private final class DocumentTextArea(initial: String) extends TextAreaContent {
  import TextAreaContent.normalize

  private var current                      = initial
  private var baseline                     = initial
  private var isDirty                      = false
  def value: String                        = current
  def defaultValue: String                 = baseline
  def setValue(value: String): Unit        = { current = normalize(value); isDirty = true }
  def setDefaultValue(value: String): Unit = { baseline = normalize(value); if (!isDirty) current = baseline }
  def reset(): Unit                        = setValue(defaultValue)
}

/** Writes the document's nodes, all into one text.
  *
  * What a page sets as an element's own styles cannot go with the element: a content security policy refuses the attribute
  * `style`. So the elements get a name and the head a style sheet, whose digest the policy can have ([[styleSheet]]). Its
  * rules are stronger than any other, as an element's own styles are.
  */
private[ui] final class DocumentWriter {
  import DocumentWriter.*

  private val out                               = new java.lang.StringBuilder(4096)
  private val sheet                             = mutable.LinkedHashMap.empty[String, Int]
  private var texts                             = 0
  private var isText                            = false // what was written last
  private var isHeard                           = false
  private var selected: DocumentElement | Null  = null
  private var isChoosing                        = false

  def html: String = out.toString

  /** The characters of all texts. */
  def length: Int = texts

  /** Whether the page listens to anything in what was written. */
  def listens: Boolean = isHeard

  /** The rules for the elements' own styles, or an empty text. */
  def styleSheet: String = sheet.map((text, number) => s""":is(#\\_#\\_#\\_,[$Styled="$number"]){$text}""").mkString("\n")

  def text(value: String): Unit = if (value.nonEmpty) {
    // Two texts, one after the other, are two for the page and would be one in the browser.
    if (isText) out.append(Boundary)
    out.append(HtmlText.escape(value))
    texts += value.length
    isText = true
  }

  def open(name: String): Unit = {
    out.append('<').append(name)
    isText = false
  }

  def attribute(name: String, value: String): Unit = if (name == "style") styled(value) else {
    if (name == Listens) isHeard = true
    out.append(' ').append(name)
    if (value.nonEmpty) { val _ = out.append("=\"").append(quoted(value)).append('"') }
  }

  def styles(declarations: Seq[(String, String)]): Unit = styled(declarations.map((name, value) => s"$name:$value").mkString(";"))

  // One element may have both, its attribute and single styles: the later ones are added.
  private var before = ""

  private def styled(text: String): Unit = before = if (before.isEmpty) text else s"$before;$text"

  def endOfTag(): Unit = {
    if (before.nonEmpty) {
      // A `<` could end the style sheet, and is the same in any value when it is written so.
      val number = sheet.getOrElseUpdate(before.replace("<", "\\3c "), sheet.size + 1)
      out.append(' ').append(Styled).append("=\"").append(number).append('"')
      before = ""
    }
    val _ = out.append('>')
  }

  def close(name: String): Unit = {
    out.append("</").append(name).append('>')
    isText = false
  }

  /** What a `<textarea>` holds. The parser leaves out a line's end that comes first. */
  def content(value: String): Unit = {
    if (value.startsWith("\n")) out.append('\n')
    val _ = out.append(HtmlText.escape(value))
  }

  def choosing(option: DocumentElement | Null)(write: => Unit): Unit = {
    selected = option
    isChoosing = option != null
    try write
    finally { selected = null; isChoosing = false }
  }

  /** Whether this option is the chosen one, or `None` if it says that itself. */
  def isChosen(option: DocumentElement): Option[Boolean] = if (isChoosing) Some(option eq selected) else None
}

private[ui] object DocumentWriter {

  /** The events that the page listens to at an element, with a space between two. */
  final val Listens = "data-remote-on"

  /** What an element has as properties, as JSON. */
  final val Properties = "data-remote-properties"

  /** The number of the rule for an element's own styles. */
  final val Styled = "data-remote-style"

  final val Boundary = "<!---->"

  private def quoted(value: String): String =
    if (value.indexOf('&') < 0 && value.indexOf('"') < 0 && value.indexOf('<') < 0) value
    else value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")

  /** A number as the browser writes it. */
  def plain(value: Any): String = value match {
    case number: Double if number == number.toLong          => number.toLong.toString
    case number: Double if number.isNaN || number.isInfinite => "null"
    case other                                               => other.toString
  }

  /** What can go to the browser is a text, a number or a boolean, as in the page itself. */
  def json(values: Map[String, Any]): String =
    values.toSeq.sortBy(_._1).map { (name, value) =>
      string(name) + ":" + (value match {
        case text: String                              => string(text)
        case _: Boolean | _: Int | _: Long | _: Double => plain(value)
        case number: Float                             => plain(number.toDouble)
        case other                                     => throw new IllegalArgumentException(s"The property '$name' got a ${other.getClass.getName}, which cannot go to the browser.")
      })
    }.mkString("{", ",", "}")

  private def string(text: String): String = {
    val out = new java.lang.StringBuilder(text.length + 2)
    out.append('"')
    text.foreach {
      case '"'                    => out.append("\\\"")
      case '\\'                   => out.append("\\\\")
      case char if char < ' '     => out.append("\\u").append(f"${char.toInt}%04x")
      case char                   => out.append(char)
    }
    out.append('"').toString
  }
}
