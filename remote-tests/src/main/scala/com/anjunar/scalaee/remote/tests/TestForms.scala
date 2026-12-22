package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.json.mapper.spi.AccessControl
import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.remote.{PageRequest, Remote}
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.ui.browser.EventRule
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.forms.ArrayForm.arrayForm
import com.anjunar.scalaee.ui.forms.Form.form
import com.anjunar.scalaee.ui.forms.Input.input
import com.anjunar.scalaee.ui.forms.TextAreaInput.textAreaInput
import com.anjunar.scalaee.ui.forms.{Form, Input, TextAreaInput}
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.memory.remembered
import com.anjunar.scalaee.ui.statement.when

import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

import scala.concurrent.duration.*

/** A form over a record that several people change, `…/client?key=…`: each key has a record of its own, the same after a
  * restart. With `issued` in the address the page shows no form.
  */
object TestForms {

  /** Which release of the application this is: the second one has another field in its model. */
  private val release = System.getProperty("remote.release", "1").toInt

  val mapper: JsonMapper = JsonMapper.builder.access(AccessControl.permitAll)
    .identity[Client](_.id).identity[NextClient](_.id).identity[Contact](_.id).identity[Paper](_.id).build()

  final case class Record(version: Long, name: String, note: String, contacts: Vector[(UUID, String, String)], isIssued: Boolean)

  private val records = new ConcurrentHashMap[String, Record]

  private def idOf(name: String): UUID = UUID.nameUUIDFromBytes(name.getBytes(UTF_8))

  private def record(key: String): Record = records.computeIfAbsent(key, key =>
    Record(3, "Anjunar", "", Vector((idOf(s"$key ada"), "Ada", "1"), (idOf(s"$key grace"), "Grace", "2")), false)
  )

  def main(page: PageRequest): AbstractComponent = {
    val key = page.http.getParameter("key").getOrElse("default")
    new Tag("main")({
      // The record comes when the page is there already, as from a service that takes its time.
      val isThere = Property(page.http.getParameter("late").isEmpty)
      when(isThere)(tag("section", "record")(show(key, record(key))))
      if (!isThere.get) summon[Tag].own(summon[Tag].environment.dispatcher.schedule(300.millis)(isThere.set(true)))
    })
  }

  private def show(key: String, known: Record)(using Tag): Unit = {
    val log    = Property("")
    val search = remembered("search", "")
    val isOpen = remembered("open", false)
    tag("p", "release") { text(s"release $release version ${known.version}") {} }
    tag("p", "log") { text(log) {} }
    val field = input("search", standalone = true) { summon[Input].setAttribute("id", "search") }
    field.value.set(search.get)
    summon[Tag].own(field.value.observe(search.set))
    tag("p", "found") { text(search.map(text => s"searching '$text'")) {} }
    tag("button", "issue", "type" -> "button") {
      on("click") { _ => val _ = records.computeIfPresent(key, (_, record) => record.copy(isIssued = true)); log.set("issued") }
      text("issue") {}
    }
    tag("button", "toggle", "type" -> "button") { on("click")(_ => isOpen.set(!isOpen.get)); text("toggle") {} }
    tag("button", "stay", "type" -> "button") { on("click")(_ => Remote.keepOpen()); text("stay") {} }
    tag("div", "scroller", "style" -> "height: 60px; overflow: auto") { tag("div", "", "style" -> "height: 900px") { text("long") {} } }

    if (known.isIssued) tag("p", "issued") { text("This is issued and does not change any more.") {} }
    else if (release == 1) edit(key, known, log)
    else editNext(key, known, log)

    // In a window that is closed at first.
    when(isOpen) {
      val _ = form("note", new Note) { val _ = input(_.text) { summon[Input].setAttribute("id", "note-text") } }
    }
    tag("div", "", "style" -> "height: 2000px") {}
  }

  private def edit(key: String, known: Record, log: Property[String])(using AbstractComponent): Unit = {
    val model = new Client
    model.id.set(idOf(key))
    model.version.set(known.version)
    model.name.set(known.name)
    model.note.set(known.note)
    model.contacts.addAll(known.contacts.map(contact))
    val _ = form("client", model) {
      on("submit", EventRule.prevent) { _ =>
        save(key, model.version.get, model.name.get, model.note.get, model.contacts, log).foreach { version =>
          model.version.set(version)
          Form.saved()
        }
      }
      fields(model.contacts)
      val _ = input(_.name) { summon[Input].setAttribute("id", "name") }
      val _ = textAreaInput(_.note) { summon[TextAreaInput].setAttribute("id", "note") }
      val _ = input(_.password) { summon[Input].setAttribute("id", "password"); summon[Input].setAttribute("type", "password") }
      val _ = arrayForm(_.contacts)(row)
    }
    tag("p", "greeting") { text(model.name.map(name => s"Hello $name")) {} }
    tag("p", "secret") { text(model.password.map(password => s"${password.length}")) {} }
  }

  private def editNext(key: String, known: Record, log: Property[String])(using AbstractComponent): Unit = {
    val model = new NextClient
    model.id.set(idOf(key))
    model.version.set(known.version)
    model.name.set(known.name)
    model.contacts.addAll(known.contacts.map(contact))
    val _ = form("client", model) {
      on("submit", EventRule.prevent) { _ => val _ = save(key, model.version.get, model.name.get, "", model.contacts, log) }
      fields(model.contacts)
      val _ = input(_.name) { summon[Input].setAttribute("id", "name") }
      val _ = input(_.city) { summon[Input].setAttribute("id", "city") }
      val _ = arrayForm(_.contacts)(row)
    }
  }

  private def contact(id: UUID, name: String, phone: String): Contact = {
    val contact = new Contact
    contact.id.set(id)
    contact.name.set(name)
    contact.phone.set(phone)
    contact
  }

  private def fields(contacts: ListProperty[Contact])(using AbstractComponent): Unit = {
    tag("button", "save") { text("save") {} }
    tag("button", "add", "type" -> "button") { on("click")(_ => contacts.add(new Contact)); text("add") {} }
    tag("button", "remove", "type" -> "button") { on("click")(_ => contacts.removeAt(0)); text("remove") {} }
  }

  private def row(using com.anjunar.scalaee.ui.forms.SubForm[Contact]): Unit = {
    val _ = input(_.name) { summon[Input].setAttribute("class", "contact") }
    val _ = input(_.phone) { summon[Input].setAttribute("class", "phone") }
  }

  /** Whoever has not seen the last version changes nothing. */
  private def save(key: String, version: Long, name: String, note: String, contacts: ListProperty[Contact], log: Property[String]): Option[Long] = {
    var saved = Option.empty[Long]
    records.computeIfPresent(key, (_, record) =>
      if (record.version != version || record.isIssued) record
      else {
        saved = Some(version + 1)
        Record(version + 1, name, note, contacts.snapshot.map(contact => (contact.id.get, contact.name.get, contact.phone.get)), false)
      }
    )
    log.set(saved.fold("someone was faster")(version => s"saved $version"))
    saved
  }
}

@reflect final class Client {
  val id: Property[UUID]              = Property(UUID.randomUUID())
  val version: Property[Long]         = Property(-1L)
  val name: Property[String]          = Property("")
  val note: Property[String]          = Property("")
  val password: Property[String]      = Property("")
  val contacts: ListProperty[Contact] = ListProperty()
}

/** The same record in the release after, which has a city and no note. */
@reflect final class NextClient {
  val id: Property[UUID]              = Property(UUID.randomUUID())
  val version: Property[Long]         = Property(-1L)
  val name: Property[String]          = Property("")
  val city: Property[String]          = Property("Hamburg")
  val contacts: ListProperty[Contact] = ListProperty()
}

@reflect final class Contact {
  val id: Property[UUID]      = Property(UUID.randomUUID())
  val name: Property[String]  = Property("")
  val phone: Property[String] = Property("")
}

@reflect final class Note { val text: Property[String] = Property("") }
