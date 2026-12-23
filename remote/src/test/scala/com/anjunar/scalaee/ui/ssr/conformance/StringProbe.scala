package com.anjunar.scalaee.ui.ssr.conformance

import com.anjunar.scalaee.ui.browser.RenderRoot
import com.anjunar.scalaee.ui.browser.conformance.{BrowserProbe, Field, NodeReader, ProbeButton}
import com.anjunar.scalaee.ui.component.{AbstractComponent, HostNode}
import com.anjunar.scalaee.ui.ssr.*
import com.anjunar.scalaee.ui.testkit.NativeTree

/** Reads the string nodes of a server render. */
object StringReader extends NodeReader:
  private def ssr(node: HostNode): SsrNode = node.asInstanceOf[SsrNode]

  def isAttached(node: HostNode): Boolean = ssr(node).parentElement.nonEmpty
  def isAnchor(node: HostNode): Boolean   = node.isInstanceOf[SsrCommentNode]
  def describe(node: HostNode): String = node match
    case text: SsrTextNode       => s"text \"${text.getText}\""
    case comment: SsrCommentNode => s"comment ${comment.text}"
    case element: SsrHostElement => element.tagName
    case other                   => other.getClass.getSimpleName
  def tree(node: HostNode): NativeTree = node match
    case text: SsrTextNode => NativeTree("text", text.getText)
    case element: SsrHostElement =>
      element.tagName match
        case "input" => NativeTree("input", element.property[String]("value").getOrElse(""))
        case "button" =>
          NativeTree("button", element.childNodes.collect { case t: SsrTextNode => t.getText }.mkString)
        case tag => NativeTree(tag, children = element.childNodes.filterNot(isAnchor).map(tree).toSeq)
    case other => NativeTree(describe(other))

/** Tier 1 on the string nodes of a server render (`SsrRoot`), on Node.js and on the JVM. A server has no events: a click runs the
  * button's handler as the browser's listener would, in a batch, and typing changes the field's value, then reports it.
  */
object StringProbe extends BrowserProbe:
  def name: String         = "string"
  def reader: NodeReader   = StringReader

  protected def renderRoot(): AbstractComponent & RenderRoot = new SsrRoot()

  protected def click(button: ProbeButton): Unit = button.fire()

  protected def type_(field: Field, text: String): Unit =
    field.host.setProperty("value", text)
    field.environment.dispatch(field.edited(text))
