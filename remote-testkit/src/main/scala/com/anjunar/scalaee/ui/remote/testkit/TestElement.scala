package com.anjunar.scalaee.ui.remote.testkit

/** An element that a [[TestPage]] shows. It stays the same one as long as the page has it, whatever becomes of it. */
final class TestElement private[testkit] (page: TestPage, private[testkit] val node: Mirror.Element) {

  def tag: String                             = node.tag
  def attribute(name: String): Option[String] = shown.attributes.get(name)
  def style(name: String): Option[String]     = shown.styles.get(name)

  /** What a user reads of it. */
  def text: String = TestPage.textOf(shown)

  /** What the page has given an element, an island above all: a text, a number or a boolean. */
  def property(name: String): Option[Any] = shown.properties.get(name)

  /** What a control holds. */
  def value: String      = shown.properties.get("value").fold("")(_.toString)
  def isChecked: Boolean = shown.properties.get("checked").contains(true)

  def isDisabled: Boolean = TestPage.isDisabled(shown)

  /** Whether the page still has it. */
  def isThere: Boolean = page.has(shown)

  /** Those in it that match a selector of a style sheet, in the document's order, now. */
  def all(selector: String): Seq[TestElement] = shown.descendants.filter(Selector.matches(selector, _)).map(new TestElement(page, _))

  // --- what a user does; each returns when the page has answered

  def click(shift: Boolean = false, ctrl: Boolean = false): Unit = page.click(node, shift, ctrl)

  /** Replaces what a field holds, as somebody who types or pastes. An island's text is whatever its program makes of it, JSON perhaps. */
  def enter(text: String): Unit = page.enter(node, text)

  /** Chooses the option of a `select` that reads like this or has this value. */
  def choose(option: String): Unit = page.choose(node, option)

  /** Chooses these files in a field of `FileUpload`. They have reached the server when this returns; what the page does with them is
    * waited for.
    */
  def attach(files: TestFile*): Unit = page.attach(node, files)

  /** Presses a key, by its name in `KeyboardEvent.key`. What the browser would type or move by it is not done, but `Enter` in a
    * field sends its form.
    */
  def press(key: String, shift: Boolean = false, ctrl: Boolean = false, alt: Boolean = false): Unit = page.press(node, key, shift, ctrl, alt)

  def scrollTo(top: Double): Unit = page.scroll(node, top)

  /** Any other event, such as an island's own, with what it says as [[com.anjunar.scalaee.ui.browser.UiEvent.detail]]. */
  def fire(event: String, detail: String = ""): Unit = page.fire(node, event, detail)

  private def shown: Mirror.Element = { page.look(); node }

  override def toString: String = s"<$tag${node.attributes.map((name, value) => s""" $name="$value"""").mkString}>"
}

/** A file that a user has, or gets from a page. */
final class TestFile(val name: String, val contentType: String, val content: Array[Byte]) {
  def text: String              = new String(content, java.nio.charset.StandardCharsets.UTF_8)
  override def toString: String = s"$name ($contentType, ${content.length} bytes)"
}

object TestFile {
  def apply(name: String, contentType: String, text: String): TestFile = new TestFile(name, contentType, text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
}
