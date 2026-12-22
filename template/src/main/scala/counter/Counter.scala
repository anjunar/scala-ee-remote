package counter

import com.anjunar.scalaee.ui.dsl.DslLayer.render
import com.anjunar.scalaee.ui.html.Button.{button, buttonType}
import com.anjunar.scalaee.ui.html.ClassDsl.{classes, classes_=}
import com.anjunar.scalaee.ui.html.ElementComponent
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.Heading.heading
import com.anjunar.scalaee.ui.html.Paragraph.paragraph
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.memory.remembered

/** The page. Every browser tab has one of its own, on the server: `count` never leaves it, only the text of it does. */
final class Counter extends ElementComponent:
  val tagName = "main"

  override def compose(): Unit =
    render(this) {
      // A property like any other, and still what it was after the server was started again.
      val count = remembered("count", 0)

      heading(1) { text("Counter") {} }
      paragraph {
        classes = Seq("count")
        text(count.map(_.toString)) {}
      }
      button("One more") {
        buttonType("button")
        on("click") { _ => count.set(count.get + 1) }
      }
      button("From the beginning") {
        buttonType("button")
        on("click") { _ => count.set(0) }
      }
    }
