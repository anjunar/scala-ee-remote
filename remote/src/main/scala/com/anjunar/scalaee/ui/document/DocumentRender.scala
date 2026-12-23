package com.anjunar.scalaee.ui.document

import com.anjunar.scalaee.ui.browser.{AsyncRenderContext, HydrationSession, NodeParent, RenderRoot, TurnDispatcher}
import com.anjunar.scalaee.ui.component.{AbstractComponent, HostNode, Runtime, UiEnvironment, UiErrorHandler}
import com.anjunar.scalaee.ui.html.{DocumentHead, HeadEntry, HeadSink}
import com.anjunar.scalaee.ui.i18n.I18nRuntime

import java.util.concurrent.TimeoutException
import scala.concurrent.Await
import scala.concurrent.duration.FiniteDuration
import scala.util.Failure

/** Writes a page once, as the document that its browser gets before the page itself (docs/ARCHITECTURE.md 4.5): a render as
  * the server render of Scala EE UI, in which no handler runs and which waits for what the page loads. It is over when
  * [[write]] returns.
  *
  * @param around
  *   what every turn of the page runs in, as for a `LivePage`
  */
private[scalaee] final class DocumentRender(i18n: I18nRuntime, errors: UiErrorHandler, around: UiEnvironment => UiEnvironment) {
  private val environment: UiEnvironment = around(new UiEnvironment(new TurnDispatcher(), errors, i18n))

  /** Builds the page, waits until everything is there that it waits for, and writes it. What fails while the page is built
    * is thrown. `look` sees the page when it is all there, `closing` is its last turn.
    */
  def write[A](within: FiniteDuration)(content: => AbstractComponent)(look: AbstractComponent => A)(closing: => Unit): DocumentRender.Written[A] = {
    val until   = System.nanoTime + within.toNanos
    val head    = new DocumentHead
    val waiting = new AsyncRenderContext(using environment.executionContext)
    val root    = new DocumentRoot(waiting)
    var page: AbstractComponent | Null = null
    try {
      val loaded = environment.dispatcher.turn {
        val made = content
        page = made
        DocumentHead.provide(head)(using made)
        Runtime.mountRoot(made, root, environment)
        waiting.drain()
      }
      val isThere =
        try { val _ = Await.ready(loaded, FiniteDuration(math.max(0L, until - System.nanoTime), "nanos")); true }
        catch { case _: TimeoutException => false }
      loaded.value match {
        case Some(Failure(error)) => throw error
        case _                    => ()
      }
      environment.dispatcher.turn {
        waiting.cancel()
        val out = new DocumentWriter
        root.container.writeChildren(out)
        new DocumentRender.Written(out.html, out.styleSheet, out.length, out.listens, head.entries, head.htmlAttributes, isThere || loaded.isCompleted, look(page.nn))
      }
    } finally environment.dispatcher.turn {
      waiting.cancel()
      try if (page != null && page.nn.isBound) page.nn.dispose()
      finally closing
    }
  }
}

private[scalaee] object DocumentRender {

  /** A page as HTML, and what it wants of the document around it.
    *
    * @param styles     the rules for the elements' own styles, for a style sheet in the head; empty if there is none
    * @param length     the characters of all texts
    * @param listens    whether the page listens to anything that its user could do
    * @param entries    what belongs into the head
    * @param attributes those of the `<html>` element
    * @param isThere    whether the page has got everything it has asked for, in time
    */
  final class Written[A](
      val html: String,
      val styles: String,
      val length: Int,
      val listens: Boolean,
      val entries: Seq[HeadEntry],
      val attributes: Seq[(String, String)],
      val isThere: Boolean,
      val seen: A
  )

  /** An element of the head, marked with its key, by which the player finds it again. */
  def html(entry: HeadEntry): String = {
    val element = new DocumentElement(entry.tagName)
    element.setAttribute(HeadSink.Marker, entry.key)
    entry.attributes.foreach((name, value) => element.setAttribute(name, value))
    if (entry.rawText) element.renderHtml().stripSuffix(s"</${entry.tagName}>") + entry.text.getOrElse("") + s"</${entry.tagName}>"
    else {
      entry.text.foreach(text => element.insertChild(0, new DocumentText(text)))
      element.renderHtml()
    }
  }

  /** The characters of all texts below a component, as [[Written.length]] counts them. */
  def lengthOf(component: AbstractComponent): Int = {
    var length = component match {
      case text: com.anjunar.scalaee.ui.html.TextComponent => text.getText.length
      case _                                               => 0
    }
    component._children.foreach(child => length += lengthOf(child))
    length
  }

  /** The components below this one, and itself, of which `pick` wants something. */
  def find[A](component: AbstractComponent)(pick: PartialFunction[AbstractComponent, A]): Seq[A] =
    pick.lift(component).toSeq ++ component._children.iterator.flatMap(find(_)(pick))
}

/** The place the page's tree goes. */
private final class DocumentRoot(waiting: AsyncRenderContext) extends AbstractComponent with RenderRoot {
  val container = new DocumentElement("")

  val asyncContext: Option[AsyncRenderContext]               = Some(waiting)
  private[ui] def nodeParent: NodeParent                     = container
  def isBrowser: Boolean                                     = false
  private[ui] def hydrationSession: HydrationSession | Null  = null
  override private[ui] def createHostNode(): HostNode | Null = container
}
