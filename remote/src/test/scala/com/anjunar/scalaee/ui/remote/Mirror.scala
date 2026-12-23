package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.browser.Engine

import scala.collection.mutable

/** A browser's side of the protocol (docs/ARCHITECTURE.md 16.3) without a browser: it keeps what the messages say, and
  * throws at a message that says something of a node it does not have.
  */
final class Mirror {
  import Mirror.*

  var root: Element                 = new Element("")
  private val nodes                 = mutable.HashMap.empty[Int, Node]
  private var last                  = 0
  val commands: mutable.ArrayBuffer[Vector[Any]] = mutable.ArrayBuffer.empty
  var operations: Int               = 0

  private val rules = mutable.ArrayBuffer.empty[Any]

  /** What it looks after for the page: the kind of each watch, and its elements. */
  val watches: mutable.LinkedHashMap[Int, (Int, Vector[Element])] = mutable.LinkedHashMap.empty

  def size: Int = nodes.size

  def begin(tree: Any): Unit = {
    nodes.clear()
    rules.clear()
    last = 0
    root = new Element("")
    number(root)
    tree.asInstanceOf[Vector[Any]].foreach(json => place(root, make(json), null))
  }

  def follow(operations: Any): Unit = operations.asInstanceOf[Vector[Vector[Any]]].foreach(operate)

  def node(number: Int): Node = nodes(number)

  def numberOf(node: Node): Int = nodes.collectFirst { case (number, known) if known eq node => number }.getOrElse(0)

  private def number(node: Node): Unit = {
    last += 1
    nodes(last) = node
  }

  private def make(json: Any): Node = json match {
    case known: Number => nodes(known.intValue)
    case text: String  =>
      val node = new Text(text)
      number(node)
      node
    case parts: Vector[?] =>
      val element = new Element(parts(0).toString)
      number(element)
      def pairs(i: Int): Map[String, Any] = parts.lift(i) match {
        case Some(members: Map[?, ?]) => members.asInstanceOf[Map[String, Any]]
        case _                        => Map.empty
      }
      element.attributes ++= pairs(1).view.mapValues(_.toString)
      parts.lift(2) match {
        case Some(children: Vector[?]) => children.foreach(child => place(element, make(child), null))
        case _                         => ()
      }
      element.styles ++= pairs(3).view.mapValues(_.toString)
      element.properties ++= pairs(4)
      element.listeners = parts.lift(5).fold(Vector.empty)(listeners)
      element
    case other => throw new IllegalArgumentException(s"no node: $other")
  }

  private def listeners(told: Any): Vector[Any] = told.asInstanceOf[Vector[Any]].map {
    case place: Number => rules(place.intValue)
    case rule          => rules += rule; rule
  }

  private def place(parent: Element, node: Node, before: Node | Null): Unit = {
    var above: Element | Null = parent
    while (above != null) {
      if (above eq node) throw new IllegalStateException("a node would be in itself")
      above = above.nn.parent
    }
    if (before != null && !(before.nn.parent eq parent)) throw new IllegalStateException("the next one is not there")
    if (node.parent != null) node.parent.nn.children -= node
    node.parent = parent
    if (before == null) parent.children += node else parent.children.insert(parent.children.indexWhere(_ eq before), node)
  }

  private def operate(operation: Vector[Any]): Unit = {
    operations += 1
    def int(i: Int): Int                 = operation(i).asInstanceOf[Number].intValue
    def element: Element                 = nodes(int(1)).asInstanceOf[Element]
    def members: Map[String, Any]        = operation(2).asInstanceOf[Map[String, Any]]
    def merge(into: mutable.Map[String, String]): Unit =
      members.foreach { (name, value) => if (value == null) into.remove(name) else into(name) = value.toString }
    operation(0) match {
      case "+" =>
        val parent = element
        val before = if (int(2) == 0) null else nodes(int(2))
        operation(3).asInstanceOf[Vector[Any]].foreach(json => place(parent, make(json), before))
      case "-" =>
        (1 until operation.length).foreach { i =>
          val node = nodes(int(i))
          node.parent.nn.children -= node
          node.parent = null
          forget(node)
        }
      case "t"                   => nodes(int(1)).asInstanceOf[Text].text = operation(2).toString
      case "a"                   => merge(element.attributes)
      case "s"                   => merge(element.styles)
      case "p"                   => element.properties ++= members
      case "l"                   => element.listeners = listeners(operation(2))
      case "w" if operation.length == 2 => watches.remove(int(1)).getOrElse(throw new IllegalStateException("a watch ended twice"))
      case "w"                   => watches(int(1)) = int(2) -> (3 until operation.length).map(i => nodes(int(i)).asInstanceOf[Element]).toVector
      case "u" | "r" | "b" | "y" | "f" | "v" | "m" | "c" => commands += operation
      case other                 => throw new IllegalArgumentException(s"no operation: $other")
    }
  }

  private def forget(node: Node): Unit = {
    if (nodes.remove(numberOf(node)).isEmpty) throw new IllegalStateException("a node was forgotten twice")
    node match {
      case element: Element => element.children.foreach(forget)
      case _                => ()
    }
  }

  def find(tag: String): Vector[Element] = root.descendants.filter(_.tag == tag)
  def text: String                       = root.textContent
}

object Mirror {
  sealed trait Node { var parent: Element | Null = null }

  final class Text(var text: String) extends Node

  final class Element(val tag: String) extends Node {
    val children   = mutable.ArrayBuffer.empty[Node]
    val attributes = mutable.TreeMap.empty[String, String]
    val styles     = mutable.TreeMap.empty[String, String]
    val properties = mutable.TreeMap.empty[String, Any]
    var listeners  = Vector.empty[Any]

    /** The rules of its listeners for `kind`: flags, keys and what they ignore. */
    def rules(kind: String): Vector[Vector[Any]] = listeners.collect {
      case `kind`                                       => Vector(0)
      case rule: Vector[?] if rule.headOption.contains(kind) => rule.tail
    }

    def descendants: Vector[Element] = children.toVector.flatMap {
      case element: Element => element +: element.descendants
      case _                => Vector.empty
    }
    def textContent: String = children.map {
      case text: Text       => text.text
      case element: Element => element.textContent
    }.mkString
    def attribute(name: String): String = attributes.getOrElse(name, "")
  }

  /** One text for a node with everything in it, in the browser and in the page: to compare them. */
  def show(node: Node): String = node match {
    case text: Text       => s"'${text.text}'"
    case element: Element =>
      shown(element.tag, element.attributes.toMap, element.styles.toMap, element.properties.toMap, element.listeners.toString, element.children.toVector.map(show))
  }

  def show(node: RemoteNode): String = node match {
    case text: RemoteText       => s"'${text.getText}'"
    case element: RemoteElement =>
      shown(
        element.tagName, element.attributePairs.toMap, element.stylePairs.toMap,
        element.shownProperties.toMap, Engine.parseJson(element.shownListeners.mkString("[", ",", "]")).toString, element.shownChildren.toVector.map(show)
      )
  }

  private def shown(
      tag: String, attributes: Map[String, String], styles: Map[String, String], properties: Map[String, Any],
      listeners: String, children: Vector[String]
  ): String = {
    def pairs(values: Map[String, Any]): String = values.toVector.sortBy(_._1).map((name, value) => s"$name=$value").mkString(",")
    s"$tag[${pairs(attributes)}][${pairs(styles)}][${pairs(properties)}][$listeners](${children.mkString(" ")})"
  }

  def parse(json: String): Map[String, Any] = Engine.parseJson(json).asInstanceOf[Map[String, Any]]
}
