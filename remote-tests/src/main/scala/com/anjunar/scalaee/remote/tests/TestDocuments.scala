package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.remote.PageRequest
import com.anjunar.scalaee.remote.ember.EmberInput.{editable, emberInput, fullRibbon, label, language, pages, pictures}
import com.anjunar.scalaee.remote.ember.{EmberInput, EmberTheme}
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.forms.Form
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import ember.editor.core.{Document, ExtensionResolver, NodeIdGenerator}
import ember.editor.document.DocumentProfile
import ember.editor.html.HtmlExport
import ember.editor.json.{DecodeConfig, DecodeLimits, DocumentJson}

import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A form with a document in Ember's editor: `…/document?key=…`, with a record of its own for each key. With `full` it has
  * the whole ribbon and pages, in German; with `bad` its record is no document.
  */
object TestDocuments {
  private val records = new ConcurrentHashMap[String, String]

  // What the editor's documents are on the server (docs/ARCHITECTURE.md 7.7).
  private val profile    = new DocumentProfile
  private val extensions = ExtensionResolver.resolve(profile.extensions(NodeIdGenerator.sequential("document")))
    .fold(errors => throw new IllegalStateException(errors.map(_.render).mkString("; ")), identity)
  private val limits     = DecodeConfig(limits = DecodeLimits(maxSourceChars = 2 * 1024 * 1024, maxNodes = 20000, maxChildren = 5000))

  /** What the browser has sent as a document, or why it is none. */
  def read(json: String): Either[String, Document] =
    DocumentJson.decodeString(json, extensions.schema, profile.json, limits).map(_.document).left.map(_.map(_.render).mkString("; "))

  /** A document with these words, as the browser would send it. */
  def example(words: String): String = {
    val empty = profile.emptyDocument(extensions.schema, NodeIdGenerator.sequential("example")).fold(errors => throw new IllegalStateException(errors.toString), identity)
    DocumentJson.encodeToString(empty, profile.json).fold(errors => throw new IllegalStateException(errors.toString), identity).replace("\"text\":\"\"", s"\"text\":\"$words\"")
  }

  def html(document: Document): String = HtmlExport.render(document, profile.html).getOrElse("")

  def main(page: PageRequest): AbstractComponent = {
    val key     = page.http.getParameter("key").getOrElse("default")
    val isFull  = page.http.getParameter("full").nonEmpty
    val isBad   = page.http.getParameter("bad").nonEmpty
    val log     = Property("")
    val mayEdit = Property(true)
    val colours = Property(EmberTheme.Light)
    val paper   = new Paper
    paper.id.set(UUID.nameUUIDFromBytes(key.getBytes(UTF_8)))
    paper.text.set(if (isBad) "{\"format\":\"other\"}" else records.getOrDefault(key, ""))
    new Tag("main")({
      val _ = form("paper", paper) {
        summon[Form[Paper]].setAttribute("id", "form")
        on("submit", EventRule.prevent) { _ =>
          read(paper.text.get) match {
            case Right(document) =>
              records.put(key, paper.text.get)
              log.set(html(document))
              Form.saved()
            case Left(error) => log.set(s"refused: $error")
          }
        }
        val input = emberInput(_.text) {
          summon[EmberInput].setAttribute("id", "text")
          label("The offer")
          pictures("/pictures")
          editable = mayEdit
          on("failed")(event => log.set(s"failed: ${event.detail}"))
          if (isFull) {
            language("de")
            fullRibbon()
            pages()
          }
        }
        tag("button", "save") { text("save") {} }
        tag("button", "lock", "type" -> "button") { on("click")(_ => mayEdit.set(!mayEdit.get)); text("lock") {} }
        tag("button", "dark", "type" -> "button") {
          on("click") { _ =>
            colours.set(EmberTheme.Dark)
            input.theme(colours.get)
          }
          text("dark") {}
        }
        tag("button", "german", "type" -> "button") { on("click")(_ => input.language("de")); text("german") {} }
        tag("button", "clear", "type" -> "button") { on("click")(_ => paper.text.set("")); text("clear") {} }
      }
      tag("p", "length") { text(paper.text.map(text => s"${text.length}")) {} }
      tag("p", "log") { text(log) {} }
    })
  }

  /** Takes pictures, and gives them out. */
  object Pictures extends HttpServlet {
    private final case class Picture(kind: String, name: String, bytes: Array[Byte])
    private val pictures = new ConcurrentHashMap[Int, Picture]
    private val last     = new AtomicInteger

    override protected def doPost(request: HttpServletRequest, response: HttpServletResponse): Unit = {
      val kind = request.contentType.getOrElse("")
      if (!Set("image/png", "image/jpeg").contains(kind)) response.sendError(415)
      else {
        val number = last.incrementAndGet()
        pictures.put(number, Picture(kind, request.getHeader("X-File-Name").getOrElse(""), request.inputStream.readNBytes(1024 * 1024)))
        response.contentType = "text/plain;charset=UTF-8"
        response.writer.write(s"/pictures/$number")
      }
    }

    override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = {
      val found = request.pathInfo.flatMap(_.drop(1).toIntOption).flatMap(number => Option(pictures.get(number)))
      if (found.isEmpty) response.sendError(404)
      else {
        response.contentType = found.get.kind
        response.setHeader("X-File-Name", found.get.name)
        response.outputStream.write(found.get.bytes)
      }
    }
  }
}
