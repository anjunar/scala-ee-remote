package com.anjunar.scalaee.ui.browser.conformance

import com.anjunar.scalaee.property.{Property, ReadOnlyListProperty, Subscription}
import com.anjunar.scalaee.ui.browser.{HtmlHost, RenderRoot}
import com.anjunar.scalaee.ui.component.*
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.{ElementComponent, TextComponent}
import com.anjunar.scalaee.ui.testkit.*
import com.anjunar.scalaee.ui.text.TextValue

import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

// Tier 1 for the browser (ARCHITECTURE 18.1, 18.3): the portable scenarios of the test kit on the browser's three
// backends, the string nodes of a server render, the DOM of a client render, and the DOM a hydration adopted. The probe
// reads the native tree back from the backend's own nodes and keeps a journal of the native operations of its hosts.

/** The native operations of the probe's hosts, in the test kit's vocabulary. The comment anchors of a virtual component
  * (6.3) are the browser's own bookkeeping: their operations carry the prefix `anchor`, so that no count of a scenario
  * sees them.
  */
object BrowserJournal extends Journal:
  private val ops = mutable.ArrayBuffer.empty[String]

  def op(text: String): Unit        = ops += text
  def reset(): Unit                 = ops.clear()
  def mark(): Int                   = ops.length
  def since(mark: Int): Seq[String] = ops.drop(mark).toSeq

/** How a probe reads a backend's nodes: whether a node is attached, how it is called, and its tree. */
trait NodeReader:
  def isAttached(node: HostNode): Boolean
  def isAnchor(node: HostNode): Boolean
  def describe(node: HostNode): String
  def tree(node: HostNode): NativeTree

/** A container of the probe whose host writes its native operations to the journal. */
trait JournaledHost extends HtmlHost:
  self: AbstractComponent =>

  def reader: NodeReader

  private def prefix(node: HostNode): String = if reader.isAnchor(node) then "anchor " else ""

  override private[ui] def createChild(child: AbstractComponent): HostNode | Null =
    val node = super.createChild(child)
    if node != null then BrowserJournal.op(s"create ${reader.describe(node)}")
    node

  override private[ui] def markVirtual(child: AbstractComponent, before: Option[HostNode]): Markers | Null =
    val markers = super.markVirtual(child, before)
    if markers != null then BrowserJournal.op(s"anchor create ${reader.describe(markers.start)}")
    markers

  override private[ui] def attachChild(child: HostNode, before: Option[HostNode]): Unit =
    val operation = if reader.isAttached(child) then "move" else "attach"
    super.attachChild(child, before)
    BrowserJournal.op(s"${prefix(child)}$operation ${reader.describe(child)}")

  override private[ui] def moveChild(child: HostNode, before: Option[HostNode]): Unit =
    super.moveChild(child, before)
    BrowserJournal.op(s"${prefix(child)}move ${reader.describe(child)}")

  override private[ui] def detachChild(child: HostNode): Unit =
    super.detachChild(child)
    BrowserJournal.op(s"${prefix(child)}detach ${reader.describe(child)}")

/** A container with a list of children: a `div`. */
final class Box(val reader: NodeReader) extends ElementComponent with JournaledHost:
  val tagName = "div"

/** One native node that shows a text: a text node, whose writes the journal records. */
final class Leaf extends TextComponent:
  override def setText(value: String): Unit =
    super.setText(value)
    hostNodeOption.foreach(_ => BrowserJournal.op(s"text \"$value\""))

/** A `button` with a text and a click handler; its label is a text the button's own host writes. */
final class ProbeButton(val reader: NodeReader) extends ElementComponent with JournaledHost:
  val tagName                              = "button"
  private[conformance] var handler: () => Unit = () => ()

  /** Runs the handler as the browser's listener does, in a batch: for a backend without events. */
  def fire(): Unit = environment.dispatch(handler())

/** A text field, the core's `ValueControl` (9.2), as an `input`: a native edit writes the holder in a batch and marks
  * the control's own write, so that it does not come back to the widget.
  */
final class Field extends ElementComponent with ValueControl[String]:
  val tagName                        = "input"
  val value: Property[String]        = Property("")
  private var toNative: Subscription = Subscription.empty

  override def compose(): Unit =
    toNative = own(value.observe(write))
    onHandler("input")(_ => edited(property[String]("value").getOrElse("")))

  private def write(text: String): Unit =
    val next = if text == null then "" else text
    setProperty("value", next)
    BrowserJournal.op(s"text input = \"$next\"")

  /** The control's change event: the value the user left in the widget. */
  def edited(text: String): Unit =
    value.set(text)
    toNative.skipPending()

/** Records each failure the root's error handler receives, in the journal (T6). */
final class JournalErrors extends UiErrorHandler:
  def handle(error: Throwable, where: String): Unit = BrowserJournal.op(s"error at $where: ${error.getMessage}")

/** A probe of one of the browser's backends: the scenario's root is a `Box` mounted into the backend's render root. */
abstract class BrowserProbe extends BackendProbe:
  def reader: NodeReader

  /** The render root of a fresh scenario, and what to do once the root box is mounted. */
  protected def renderRoot(): AbstractComponent & RenderRoot
  protected def mounted(root: Box): Unit = ()

  /** The user clicks the button, or types `text` into the field. */
  protected def click(button: ProbeButton): Unit
  protected def type_(field: Field, text: String): Unit

  override def reset(): Unit = BrowserJournal.reset()

  def journal: Journal = BrowserJournal

  def run(options: RootOptions)(scenario: ProbeDsl ?=> Unit): Unit =
    val dsl = new BrowserProbeDsl(this, options)
    mounted(dsl.root)
    scenario(using dsl)

  private[conformance] def newRoot(options: RootOptions, dispatcher: ManualDispatcher): (UiEnvironment, Box) =
    val environment = new UiEnvironment(dispatcher, new JournalErrors, options.i18n, options.checkThreads)
    (environment, DslLayer.root(new Box(reader), renderRoot(), environment) {})

  private[conformance] def clickOn(button: ProbeButton): Unit = click(button)
  private[conformance] def typeInto(field: Field, text: String): Unit = type_(field, text)

final class BrowserProbeDsl(probe: BrowserProbe, options: RootOptions) extends ProbeDsl:
  val dispatcher                 = new ManualDispatcher
  private val created            = probe.newRoot(options, dispatcher)
  val environment: UiEnvironment = created._1
  val root: Box                  = created._2
  private def reader: NodeReader = probe.reader

  def box(body: AbstractComponent ?=> Unit)(using AbstractComponent): AbstractComponent =
    DslLayer.child(new Box(reader))((b: Box) ?=> body(using b))

  def leaf[T](text: T)(using tv: TextValue[T], parent: AbstractComponent): AbstractComponent =
    DslLayer.child(new Leaf) {
      val self = summon[Leaf]
      TextValue.applyTo(text)(self.setText)(using tv, self)
    }

  def button[T](text: T)(handler: => Unit)(using tv: TextValue[T], parent: AbstractComponent): AbstractComponent =
    DslLayer.child(new ProbeButton(reader)) {
      val self = summon[ProbeButton]
      val label = DslLayer.child(new Leaf) {}
      TextValue.applyTo(text)(label.setText)(using tv, self)
      self.handler = () => handler
      self.onClickHandler(_ => handler)
    }

  def field(source: Property[String])(using AbstractComponent): ValueControl[String] =
    DslLayer.child(new Field)(summon[Field].bindValue(source))

  // The browser has no container with named places and no virtualised list in its core (18.3: where it has one).
  val slots: Option[SlotProbe] = None
  val cells: Option[CellProbe] = None

  def snapshot(): NativeTree = snapshot(root)

  def snapshot(component: AbstractComponent): NativeTree =
    component.hostNodeOption match
      case Some(node) => reader.tree(node)
      case None =>
        NativeTree("virtual", children = component.physicalHosts.filterNot(reader.isAnchor).map(reader.tree))

  def activate(component: AbstractComponent): Unit = probe.clickOn(component.asInstanceOf[ProbeButton])

  def edit(control: ValueControl[String], text: String): Unit = probe.typeInto(control.asInstanceOf[Field], text)

  def settle(): Unit = dispatcher.runPending()

  def advance(time: FiniteDuration): Unit = dispatcher.advance(time)

  def offUiThread[A](body: => A): A =
    dispatcher.uiThread = false
    try body
    finally dispatcher.uiThread = true

  def journal: Journal = BrowserJournal
