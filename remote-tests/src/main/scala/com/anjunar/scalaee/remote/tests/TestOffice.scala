package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.component.AbstractComponent.own
import com.anjunar.scalaee.ui.forms.Form
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.InputContainer.inputContainer
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.statement.{foreach, when}

/** What somebody in an office does all day, for the load runs ([[LoadRun]]): a word is searched among a thousand customers
  * with each letter that is typed, the first 25 are shown, and one is opened in a form, changed and saved.
  */
object TestOffice {
  final val Rows = 25

  final case class Person(id: Int, name: String, city: String, mail: String, phone: String, since: String)

  val people: Vector[Person] = {
    val names  = Vector("Ada", "Bea", "Carl", "Dora", "Emil", "Frida", "Georg", "Hanna", "Ivo", "Jana")
    val cities = Vector("Aachen", "Berlin", "Celle", "Dresden", "Emden", "Fulda", "Gera", "Halle", "Ilmenau", "Jena")
    Vector.tabulate(1000)(number =>
      Person(
        number + 1, s"${names(number % 10)} ${names(number / 10 % 10)}son ${number + 1}", cities(number / 100),
        s"${names(number % 10).toLowerCase}.${number + 1}@example.org", f"+49 30 ${number * 7919 % 1000000}%06d", s"${2000 + number % 27}-0${number % 9 + 1}-1${number % 10}"
      )
    )
  }

  def main: Tag = new Tag("main")({
    val opened = Property(Option.empty[Person])
    val saved  = Property(0)
    tag("p", "saved") { text(saved.map(count => s"saved $count")) {} }
    when(opened.map(_.isEmpty))(list(opened.set))
    when(opened.map(_.nonEmpty))(edit(opened.get.get) { opened.set(None); saved.set(saved.get + 1) })
  })

  private def list(open: Option[Person] => Unit)(using AbstractComponent): Unit = {
    val shown  = ListProperty.from(people.take(Rows))
    val search = input("search", standalone = true) { summon[Input].setAttribute("id", "search") }
    own(search.value.observe { value =>
      val word = value.toLowerCase
      shown.setAll(people.iterator.filter(_.name.toLowerCase.contains(word)).take(Rows))
    })
    tag("table") {
      tag("thead") { tag("tr") { Seq("Name", "City", "Mail", "Phone", "Since", "").foreach(title => tag("th") { text(title) {} }) } }
      tag("tbody") {
        foreach(shown) { person =>
          tag("tr") {
            Seq(person.name, person.city, person.mail, person.phone, person.since).foreach(value => tag("td") { text(value) {} })
            tag("td") {
              tag("button", s"open-${person.id}", "type" -> "button") {
                on("click")(_ => open(Some(person)))
                text("Open") {}
              }
            }
          }
        }
      }
    }
  }

  private def edit(person: Person)(done: => Unit)(using AbstractComponent): Unit = {
    val model = new CustomerForm
    model.name.set(person.name)
    model.mail.set(person.mail)
    val _ = form(model) {
      val editor = summon[Form[CustomerForm]]
      inputContainer("Name") { val _ = input("name") { summon[Input].setAttribute("id", "name") } }
      inputContainer("Mail") { val _ = input("mail") { summon[Input].setAttribute("id", "mail") } }
      tag("p", "greeting") { text(model.name.map(name => s"Dear $name,")) {} }
      tag("button", "save", "type" -> "button") {
        on("click")(_ => if (editor.validate()) done)
        text("Save") {}
      }
    }
  }
}
