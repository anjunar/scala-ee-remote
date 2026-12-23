package com.anjunar.scalaee.ui.remote.sample

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.ui.dsl.DslLayer.render
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.Placeholder.{placeholder, placeholder_=}
import com.anjunar.scalaee.ui.html.AttributeDsl.{id, id_=, lang, lang_=}
import com.anjunar.scalaee.ui.html.Body.body
import com.anjunar.scalaee.ui.html.Button.{button, buttonType}
import com.anjunar.scalaee.ui.html.EventDsl.onClick
import com.anjunar.scalaee.ui.html.Head.head
import com.anjunar.scalaee.ui.html.Heading.heading
import com.anjunar.scalaee.ui.html.Paragraph.paragraph
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.{DocumentHead, HeadEntry, Html}
import com.anjunar.scalaee.ui.remote.{RemoteClient, Waking}

/** What everybody sees of the office. Most visitors only read, and the server has nothing of them but the document that it has sent: the
  * page comes alive with the first sign of its user, or as `waking` says else.
  */
final class Front(waking: Waking) extends Html {
  private val top = new DocumentHead

  override def compose(): Unit = {
    DocumentHead.provide(top)(using this)
    top.bind(HeadEntry.charset(), HeadEntry.title("The office"), RemoteClient.script(s"/${RemoteClient.fileName}", socket = Front.Socket, waking))(using this)
    render(this) {
      lang = "en"
      head {}
      body {
        val answer = Property("")
        heading(1) { text("The office") {} }
        paragraph { text("Open from Monday to Friday, from nine to five.") {} }
        val name = input("name", standalone = true) { placeholder = "Your name" }
        val _ = button("Call me") {
          buttonType("button")
          onClick(_ => answer.set(if (name.value.get.isBlank) "Who are you?" else s"We will call you, ${name.value.get.trim}."))
        }
        paragraph { id = "answer"; text(answer) {} }
      }
    }
  }
}

object Front {
  val Address: String = "/welcome"

  /** The address of [[FrontEndpoint]]. */
  final val Socket = "/welcome/ui"
}
