package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.remote.ember.EmberInput
import munit.FunSuite

/** A document in Ember's editor as a field of a page (docs/ARCHITECTURE.md 7.7), as the server sees it. How it is in a
  * browser is npm/browser-tests/test/documents.spec.mjs.
  */
class EmberSuite extends FunSuite {
  private var server: TestServer = null.asInstanceOf[TestServer]
  override def beforeAll(): Unit = server = new TestServer(0)
  override def afterAll(): Unit  = server.stop()

  private def open(path: String): Visitor#Line = {
    val browser = new Visitor(server.address)
    browser.open(path, browser.start("/editors"))
  }

  private def edit(line: Visitor#Line, json: String): Unit =
    line.say(line.edit("text", "\"" + json.replace("\\", "\\\\").replace("\"", "\\\"") + "\"", isText = false))

  test("the server gives out the editor and its style sheet") {
    val line   = open("/editors/document?key=files")
    val batch  = line.expect("[")
    assert(batch.contains("\"ember-document\"") && batch.contains("\"label\",\"The offer\"") && batch.contains("\"/pictures\""), batch)
    val script = "\"(/_remote/ember-[0-9a-f]{16}\\.js)\"".r.findFirstMatchIn(batch).get.group(1)
    val styles = "\"(/_remote/ember-0-[0-9a-f]{16}\\.css)\"".r.findFirstMatchIn(batch).get.group(1)
    val visitor = new Visitor(server.address)
    assert(visitor.get(script).body.contains("ember-document"))
    val sheet  = visitor.get(styles).body
    // The toolbar's, which has the dialogs, the ribbon's and its own.
    for (rule <- Seq(".ember-dialog ", ".ember-ribbon ", "ember-document .ember-document-editor__surface")) assert(sheet.contains(rule), rule)
    assertEquals(EmberInput.code.name, "ember")
    line.say("bye")
  }

  test("what the browser sends is a document or is refused") {
    val document = TestDocuments.example("Straße <b>")
    val line     = open("/editors/document?key=saved")
    line.expectBatch("\"text\"")
    edit(line, document)
    line.expectBatch(s"\"${document.length}\"")
    line.say(line.message("form", "submit"))
    line.expectBatch("Straße &lt;b")
    edit(line, "{\"format\":\"ember\"}")
    line.expectBatch("\"18\"")
    line.say(line.message("form", "submit"))
    line.expectBatch("refused: ")
    line.say("bye")
  }
}
