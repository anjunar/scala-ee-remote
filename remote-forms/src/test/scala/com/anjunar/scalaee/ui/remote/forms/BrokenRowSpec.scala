package com.anjunar.scalaee.ui.remote.forms

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent, UiEnvironment}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.forms.Form
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.html.Button.{button, buttonType}
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.EventDsl.onClick
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.remote.testkit.TestPage
import com.anjunar.scalaee.ui.remote.{RemoteSettings, RemoteStates, RemoteUi}
import com.anjunar.scalaee.ui.ssr.UiServer
import com.anjunar.scalaee.ui.statement.foreach
import org.scalatest.funsuite.AnyFunSuite

import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** What a page does with a form of which a row fails while it is mounted: it goes on, and so does what the form remembers. */
class BrokenRowSpec extends AnyFunSuite {
  private object Open extends RemoteStates {
    def close(state: String, user: Option[String]): String         = state
    def open(closed: String, user: Option[String]): Option[String] = Some(closed)
  }

  test("a row that fails is said once, and what is entered in the form goes on being remembered") {
    val id                         = UUID.randomUUID()
    var isBroken                   = true
    val log                        = new CopyOnWriteArrayList[String]
    var shown: Form[Client] | Null = null
    // As an application that shows its user what has failed: the page changes by it.
    val failure  = Property("")
    val settings = RemoteSettings.default.withStates(new RemoteForms(Open)).withEnvironment { _ =>
      new UiEnvironment(UiServer.environment().dispatcher, (error, where) => { log.add(s"$where: ${error.getMessage}"); failure.set(s"Failure ${log.size}") })
    }
    val ui = new RemoteUi(_ => new AbstractCustomComponent {
      override def compose(): Unit = DslLayer.render(this) {
        val client = new Client
        client.id.set(id)
        client.version.set(3)
        shown = form(client) {
          input(_.name) {}
          foreach(client.people) { _ =>
            div {
              input("note") {}
              // No member of the form's model.
              if (isBroken) input("fone") {}
            }
          }
          button("Add") { buttonType("button"); onClick(_ => client.people.add(new Contact)) }
        }
        text(failure) {}
      }
    }, settings)

    val page = TestPage(ui)
    page.button("Add").click()
    assert(page.text.contains("Failure 1"))
    assert(log.size == 1 && log.get(0).contains("fone"), log)
    // As long as the page would have asked the form again, twice.
    Thread.sleep(1200)
    page.field("name").enter("Anjunar")
    assert(shown.nn.fields.keySet == Set("name"))
    assert(page.all("input").size == 1)
    assert(shown.nn.controls.snapshot.forall(!_.asInstanceOf[AbstractComponent].isDisposed))
    Thread.sleep(600)
    assert(log.size == 1, log)
    assert(!page.isOver)

    // The row is an entry as well, and is there in the next page.
    isBroken = false
    page.reload()
    assert(page.all("input").size == 2)
    assert(page.field("name").value == "Anjunar")
    page.close()
  }
}
