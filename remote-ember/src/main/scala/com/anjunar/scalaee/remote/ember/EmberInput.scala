package com.anjunar.scalaee.remote.ember

import com.anjunar.scalaee.property.ReadOnlyProperty
import com.anjunar.scalaee.remote.IslandCode
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.forms.{Converter, FieldBinding, Formular, IslandInput}

/** A document in the editor Ember, as a field of a form in a page that runs on the server (docs/ARCHITECTURE.md 7.7). The
  * editor runs in the browser; the page has the document's text and what is changed in it.
  *
  * {{{
  * RemoteSettings().addIslands(EmberInput.code)
  *
  * form("offer", offer) {
  *   emberInput(_.text) {
  *     label("The offer's text")
  *     pictures("/service/pictures")
  *   }
  * }
  * }}}
  *
  * The text is the document as Ember's JSON, and empty as long as nothing has been written. It comes from the user's
  * browser, as every field's: `scala-ee-ui-ember-document-formats` reads it on the server, refuses what is no document, and
  * makes HTML of it.
  */
final class EmberInput private[ember] (name: String, standalone: Boolean)(using AbstractComponent)
    extends IslandInput(EmberInput.TagName, name, EmberInput.code.entries, standalone) {

  /** What a screen reader calls it. */
  def label(name: String): Unit = setProperty("label", name)

  /** The language of its buttons, the document's if nobody says otherwise. Ember has German and English. */
  def language(tag: String): Unit = setProperty("language", tag)

  /** The whole ribbon, as in a word processor, and not one line with what a letter needs. */
  def fullRibbon(): Unit = setProperty("ribbon", "full")

  /** The document is shown on pages, and the user may switch to the text alone. */
  def pages(): Unit = setProperty("pages", true)

  /** The ribbon's colours. */
  def theme(theme: EmberTheme): Unit = setProperty("theme", theme.toString.toLowerCase)

  /** Where pictures go that the user takes from a file: an address of the application's. It gets a `POST` with the picture,
    * its type as `Content-Type` and its name, percent-encoded, as `X-File-Name`, and answers with the address for the
    * document, as text. Without one the user can only name pictures that have an address already.
    */
  def pictures(address: String): Unit = setProperty("pictures", address)
}

/** The colours of the ribbon; `Auto` is what the user's system has. */
enum EmberTheme { case Light, Dark, Auto }

object EmberInput {
  export com.anjunar.scalaee.ui.forms.Editable.{editable, editable_=, editableProperty}

  private[ember] final val TagName = "ember-document"

  /** The editor's program and its style sheet, for `RemoteSettings.addIslands`. What is chosen in a document, its cells
    * and its marks, Ember shows with style sheets that it writes itself.
    */
  val code: IslandCode = IslandCode("ember", getClass, "ember.js", "ember.css").withInlineStyles

  /** The document in the member that `selector` names. */
  inline def emberInput[M, V](using form: Formular[M])(inline selector: M => ReadOnlyProperty[V])(
      body: EmberInput ?=> Unit
  )(using parent: AbstractComponent, converter: Converter[V, String]): EmberInput =
    bound(IslandInput.binding(selector), false)(body)

  /** A document bound by name to a `String` holder. */
  def emberInput(name: String, standalone: Boolean = false)(body: EmberInput ?=> Unit = {})(using AbstractComponent): EmberInput =
    bound(FieldBinding.byName(name), standalone)(body)

  /** For `emberInput`. */
  def bound(binding: FieldBinding, standalone: Boolean)(body: EmberInput ?=> Unit)(using AbstractComponent): EmberInput =
    IslandInput.bound(new EmberInput(binding.name, standalone), binding)(body)

  def label(name: String)(using input: EmberInput): Unit       = input.label(name)
  def language(tag: String)(using input: EmberInput): Unit     = input.language(tag)
  def fullRibbon()(using input: EmberInput): Unit              = input.fullRibbon()
  def pages()(using input: EmberInput): Unit                   = input.pages()
  def theme(theme: EmberTheme)(using input: EmberInput): Unit  = input.theme(theme)
  def pictures(address: String)(using input: EmberInput): Unit = input.pictures(address)
}
