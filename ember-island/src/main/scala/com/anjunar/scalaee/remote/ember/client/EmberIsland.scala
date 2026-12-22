package com.anjunar.scalaee.remote.ember.client

import com.anjunar.scalaee.property.{ReadOnlyProperty, Subscription}
import com.anjunar.scalaee.ui.browser.IslandElement
import ember.editor.actions.{ActionText, DocumentRibbon, DocumentViewOption, RibbonOptions}
import ember.editor.browserhandles.{BrowserHandles, MenuHost}
import ember.editor.core.{Affinity, NodeId, Point, RangeSelection}
import ember.editor.documentcontrol.{DocumentEditor, DocumentEditorOptions}
import ember.editor.icons.EmberIcons
import ember.editor.input.WriteIntent
import ember.editor.page.PageViews
import ember.editor.ribbon.{EditorRibbon, RibbonTheme}
import org.scalajs.dom

import scala.scalajs.js

/** Ember's document editor in the element of an `EmberInput`: a field whose text is the document's JSON, and empty as long
  * as nobody has written anything.
  */
private[client] final class EmberIsland(island: IslandElement) {
  private val language = island.property("language", "")
  private val label    = island.property("label", "")
  private val ribbon   = island.property("ribbon", "line")
  private val theme    = island.property("theme", "light")
  private val pages    = island.property("pages", false)
  private val pictures = island.property("pictures", "")
  private val isFixed  = island.property("readOnly", false)

  // The editor puts a class on its element, and those of the island are the page's.
  private val host                           = dom.document.createElement("div")
  private var editor: Option[DocumentEditor] = None
  private var shown                          = "" // what the editor began with
  private var isStale                        = false
  private var isGone                         = false

  island.element.appendChild(host)
  island.field(() => editor.fold(shown)(_.json))(show)
  island.view(() => place)(goTo)
  // What an editor is made with makes another one, with the document as it is now.
  Seq[ReadOnlyProperty[?]](language, label, ribbon, pages, pictures).foreach(option => island.own(option.onChange((_, _) => renew())))
  island.own(isFixed.onChange((_, fixed) => editor.foreach(_.editable = !fixed)))
  island.own(theme.onChange((_, _) => paint()))
  island.onFocus(editor.foreach(takeFocus))
  island.own(Subscription.onClose {
    isGone = true
    close()
    host.remove()
  })

  private def renew(): Unit = if (!isStale) {
    isStale = true
    val run: js.Function0[Unit] = () => {
      isStale = false
      if (!isGone) {
        val before = place
        show(island.element.asInstanceOf[js.Dynamic].value.asInstanceOf[String])
        goTo(before)
      }
    }
    val _ = js.Dynamic.global.queueMicrotask(run)
  }

  private def show(text: String): Unit = {
    val hadFocus = host.contains(dom.document.activeElement)
    close()
    shown = text
    DocumentEditor.mount(host, Option.when(text.nonEmpty)(text), options) match {
      case Right(made) =>
        editor = Some(made)
        made.editable = !isFixed.get
        val _ = made.session.onCommit(commit => if (!commit.changes.isEmpty) island.changed())
        paint()
        if (hadFocus) takeFocus(made)
      case Left(error) =>
        // The page keeps the text as it is: nobody can change it here.
        val said = dom.document.createElement("p")
        said.setAttribute("role", "alert")
        said.textContent = if (words.language == "de") "Dieses Dokument kann nicht angezeigt werden." else "This document cannot be shown."
        host.appendChild(said)
        island.tell("failed", error)
    }
  }

  /** Where the cursor is, or what is chosen, as another editor of the same document understands it. */
  private def place: String = editor.flatMap(_.session.selection) match {
    case Some(RangeSelection(anchor, focus)) => js.JSON.stringify(js.Array(written(anchor), written(focus)))
    case _                                   => ""
  }

  private def goTo(place: String): Unit = if (place.nonEmpty) editor.foreach { editor =>
    val points = js.JSON.parse(place).asInstanceOf[js.Array[js.Array[Any]]]
    // One that is not there any more is refused, and the cursor stays.
    val _ = editor.session.update { transaction => val _ = transaction.select(RangeSelection(point(points(0)), point(points(1)))) }
    if (host.contains(dom.document.activeElement)) takeFocus(editor)
  }

  /** The focus alone would put the cursor at the beginning. */
  private def takeFocus(editor: DocumentEditor): Unit = {
    editor.focus()
    val _ = editor.selection.write(editor.session.selection, WriteIntent.Explicit)
  }

  private def written(point: Point): js.Array[Any] = {
    val isText = point match { case _: Point.Text => true; case _ => false }
    js.Array(isText, point.owner.value, point.offset, point.affinity == Affinity.Before)
  }

  private def point(written: js.Array[Any]): Point = {
    val (node, offset) = (NodeId(written(1).asInstanceOf[String]), written(2).asInstanceOf[Int])
    val affinity       = if (written(3) == true) Affinity.Before else Affinity.After
    if (written(0) == true) Point.Text(node, offset, affinity) else Point.Children(node, offset, affinity)
  }

  private def close(): Unit = {
    editor.foreach(_.dispose())
    editor = None
    host.textContent = ""
  }

  private def words: ActionText =
    ActionText.forLanguage(if (language.get.isEmpty) dom.document.documentElement.asInstanceOf[dom.html.Html].lang else language.get)

  private def options: DocumentEditorOptions = {
    val full   = RibbonOptions().withIcons(EmberIcons)
    val shaped = if (ribbon.get == "full") full else full.withBase(DocumentRibbon.mail)
    val stored = if (pictures.get.isEmpty) shaped else shaped.withPictures(new PostedPictures(pictures.get, words))
    DocumentEditorOptions(
      text = words,
      view = if (pages.get) DocumentViewOption.Page else DocumentViewOption.FlowOnly,
      name = if (label.get.isEmpty) "Document" else label.get,
      pages = Option.when(pages.get)(PageViews.pages()),
      additions = Vector(new BrowserHandles(MenuHost.withIcons(EmberIcons)), EditorRibbon.addition(stored))
    )
  }

  private def paint(): Unit = {
    val chosen = theme.get match {
      case "dark" => RibbonTheme.Dark
      case "auto" => RibbonTheme.Auto
      case _      => RibbonTheme.Light
    }
    editor.flatMap(EditorRibbon.of).foreach(_.theme = chosen)
  }
}
