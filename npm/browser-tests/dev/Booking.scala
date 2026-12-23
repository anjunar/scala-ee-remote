package counter

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.dsl.DslLayer.render
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.InputContainer.inputContainer
import com.anjunar.scalaee.ui.forms.TextAreaInput.textAreaInput
import com.anjunar.scalaee.ui.html.Button.{button, buttonType}
import com.anjunar.scalaee.ui.html.ElementComponent
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.Heading.heading
import com.anjunar.scalaee.ui.html.Paragraph.paragraph
import com.anjunar.scalaee.ui.html.TextComponent.text

/** The page of dev.mjs. */
final class Booking extends ElementComponent:
  val tagName = "main"

  override def compose(): Unit =
    render(this) {
      heading(1) { text("Booking") {} }
      val booking = new BookingForm
      form("booking", booking) {
        on("submit", EventRule.prevent) { _ => () }
        inputContainer("Guest") { input(_.guest) {} }
        inputContainer("Wishes") { textAreaInput(_.wishes) {} }
        button("Another night") {
          buttonType("button")
          on("click") { _ => booking.nights.set(booking.nights.get + 1) }
        }
      }
      paragraph { text(booking.nights.map(nights => s"Nights: $nights")) {} }
    }

@reflect final class BookingForm:
  val guest: Property[String]  = Property("")
  val wishes: Property[String] = Property("")
  val nights: Property[Int]    = Property(1)
