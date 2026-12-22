package com.anjunar.scalaee.ui.remote.tests

import com.anjunar.scalaee.ui.html.{BrowserHeadSink, DocumentHead}
import org.scalajs.dom

/** Connects a registry to the document's head as the component `Head` does for an application that renders the whole
  * document, which the test's shell does not.
  */
object ShellHead {
  def connect(head: DocumentHead): Unit = head.connect(new BrowserHeadSink(dom.document.head, None))
}
