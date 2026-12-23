package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.browser.{Engine, EventDetails, RenderRoot}
import com.anjunar.scalaee.ui.browser.conformance.{Box, BrowserProbe, Field, NodeReader, ProbeButton}
import com.anjunar.scalaee.ui.component.{AbstractComponent, HostNode}
import com.anjunar.scalaee.ui.ssr.conformance.StringProbe
import com.anjunar.scalaee.ui.ssr.{SsrCommentNode, SsrNode}
import com.anjunar.scalaee.ui.testkit.NativeTree
import com.anjunar.scalaee.ui.testkit.conformance.{Conformance, Scenarios}
import org.scalatest.funsuite.AnyFunSuite

/** Tier 1 (18.1) on the third backend: the portable scenarios, read back from what a browser shows of the tree. */
class RemoteTier1Spec extends AnyFunSuite {

  /** A living tree and its browser. A read brings the browser up to date first, as the end of a turn does. */
  private object Probe extends BrowserProbe {
    val name: String = "remote"

    private var tree   = new RemoteTree(() => (), _())
    private var mirror = new Mirror

    val reader: NodeReader = new NodeReader {
      def isAttached(node: HostNode): Boolean = node.asInstanceOf[SsrNode].parentElement.nonEmpty
      def isAnchor(node: HostNode): Boolean   = node.isInstanceOf[SsrCommentNode]

      def describe(node: HostNode): String = node match {
        case text: RemoteText       => s"text \"${text.getText}\""
        case comment: SsrCommentNode => s"comment ${comment.text}"
        case element: RemoteElement => element.tagName
        case other                  => other.getClass.getSimpleName
      }

      def tree(node: HostNode): NativeTree = shown(node.asInstanceOf[RemoteNode])
    }

    protected def renderRoot(): AbstractComponent & RenderRoot = {
      tree = new RemoteTree(() => (), _())
      mirror = new Mirror
      new RemoteRoot(tree, "/", "")
    }

    override protected def mounted(root: Box): Unit = {
      val out = new JsonText
      tree.writeAll(out)
      mirror.begin(Engine.parseJson(out.toString))
    }

    private def update(): Unit = {
      val out = new JsonText
      tree.writeChanges(out)
      mirror.follow(Engine.parseJson(s"[$out]"))
    }

    private def shown(node: RemoteNode): NativeTree = {
      update()
      if (node.number == 0) throw new IllegalStateException("the browser does not have this node")
      read(mirror.node(node.number))
    }

    private def read(node: Mirror.Node): NativeTree = node match {
      case text: Mirror.Text       => NativeTree("text", text.text)
      case element: Mirror.Element =>
        element.tag match {
          case "input"  => NativeTree("input", element.properties.getOrElse("value", "").toString)
          case "button" => NativeTree("button", element.textContent)
          case tag      => NativeTree(tag, children = element.children.toVector.map(read))
        }
    }

    protected def click(button: ProbeButton): Unit = happen(button, "click")

    protected def type_(field: Field, text: String): Unit = {
      update()
      val element = field.host.asInstanceOf[RemoteElement]
      mirror.node(element.number).asInstanceOf[Mirror.Element].properties("value") = text
      element.typed(text)
      happen(field, "input")
    }

    private def happen(component: AbstractComponent & com.anjunar.scalaee.ui.html.ElementComponent, kind: String): Unit = {
      update()
      val element = component.host.asInstanceOf[RemoteElement]
      if (!mirror.node(element.number).asInstanceOf[Mirror.Element].listeners.split(' ').contains(kind))
        throw new IllegalStateException(s"the browser does not tell of a $kind")
      component.environment.run(kind)(element.fire(kind, new RemoteUiEvent(EventDetails.empty, element)))
    }
  }

  test("the scenarios of every backend") {
    val log         = new StringBuilder
    val conformance = new Conformance(Probe, line => log.append(line).append('\n'))
    Scenarios.run(conformance)
    assert(conformance.failures == 0, log.toString)

    val string = new Conformance(StringProbe, _ => ())
    Scenarios.run(string)
    assert(conformance.checks == string.checks)
  }
}
