package com.anjunar.scalaee.ui.remote.forms

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.json.mapper.spi.AccessControl
import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.reflection.TypeToken
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.ui.forms.FormDraft.Answer
import com.anjunar.scalaee.ui.forms.{FormDraft, FormField}
import org.scalatest.funsuite.AnyFunSuite

import java.util.UUID

/** As the ORM's: an identity from the beginning, and a version below zero until it is saved. */
@reflect final class Client {
  val id: Property[UUID]              = Property(UUID.randomUUID())
  val version: Property[Long]         = Property(-1L)
  val name: Property[String]          = Property("")
  val password: Property[String]      = Property("")
  val note: Property[Option[String]]  = Property(None)
  val people: ListProperty[Contact]   = ListProperty()
}

@reflect final class Contact {
  val id: Property[UUID]      = Property(UUID.randomUUID())
  val name: Property[String]  = Property("")
  val phone: Property[String] = Property("")
}

/** A client as another release has it. */
@reflect final class LaterClient {
  val id: Property[UUID]            = Property(UUID.randomUUID())
  val version: Property[Long]       = Property(-1L)
  val name: Property[String]        = Property("")
  val city: Property[String]        = Property("Hamburg")
  val people: ListProperty[Contact] = ListProperty()
}

/** Without an identity: the settings of something. */
@reflect final class Options {
  val color: Property[String] = Property("")
  val size: Property[Int]     = Property(0)
}

/** What a mapper knows that reads an application's REST answers as well. */
@reflect final class Slice[E] { var items: List[E] = Nil }

@reflect final class Strange { val thread: Property[Thread | Null] = Property(null) }

class JsonFormsSpec extends AnyFunSuite {
  private def assertEquals(one: Any, other: Any): Unit = { val _ = assert(one == other) }

  private val mapper = JsonMapper.builder.access(AccessControl.permitAll)
    .identity[Client](_.id).identity[LaterClient](_.id).identity[Contact](_.id).build()
  private val forms = new JsonForms(mapper)

  private def watch[M <: AnyRef](model: M)(using token: TypeToken[M]): FormDraft = forms.watch(model, token).get

  private def contact(name: String, id: UUID = UUID.randomUUID()): Contact = {
    val contact = new Contact
    contact.id.set(id)
    contact.name.set(name)
    contact
  }

  private val (ada, grace) = (UUID.randomUUID(), UUID.randomUUID())
  private val id           = UUID.randomUUID()

  /** The client as the database has it: every page loads its own. */
  private def loaded(version: Long = 3): Client = {
    val client = new Client
    client.id.set(id)
    client.version.set(version)
    client.name.set("Anjunar")
    client.people.addAll(Seq(contact("Ada", ada), contact("Grace", grace)))
    client
  }

  private def names(client: Client): Seq[String] = client.people.snapshot.map(_.name.get)

  test("an unchanged model has no entries") {
    assertEquals(watch(loaded()).entries(Nil), None)
    assertEquals(watch(new Client).entries(Nil), None)
  }

  test("what the user changed comes back, new rows and what is in them as well") {
    val before = loaded()
    val draft  = watch(before)
    before.name.set("Anjunar GmbH")
    before.note.set(Some("calls back"))
    before.people(1).phone.set("040")
    before.people.add(contact("Edsger"))
    before.people.add(contact(""))
    before.people(3).phone.set("half")
    val text = draft.entries(Nil).get

    val after = loaded()
    val next  = watch(after)
    assertEquals(next.restore(text), Answer.Restored(true))
    assertEquals(after.name.get, "Anjunar GmbH")
    assertEquals(after.note.get, Some("calls back"))
    assertEquals(names(after), Seq("Ada", "Grace", "Edsger", ""))
    assertEquals(after.people.snapshot.map(_.phone.get), Vector("", "040", "", "half"))
    assertEquals(after.people(2).id.get, before.people(2).id.get)
    // And once more: the page may end again.
    assertEquals(next.entries(Nil), Some(text))
  }

  test("a mapper that knows generic classes as well brings a new record back") {
    val mapper = JsonMapper.builder.access(AccessControl.permitAll).identity[Client](_.id).identity[Contact](_.id).build()
    val forms  = new JsonForms(mapper)
    val token  = summon[TypeToken[Client]]
    mapper.bindingOf[Slice[Contact]]
    val before = new Client
    val draft  = forms.watch(before, token).get
    before.name.set("Anjunar")
    before.people.add(contact("Ada"))
    val after = new Client
    assertEquals(forms.watch(after, token).get.restore(draft.entries(Nil).get), Answer.Restored(true))
    assertEquals(after.name.get, "Anjunar")
    assertEquals(names(after), Seq("Ada"))
  }

  test("dropping them brings the model back as it was") {
    val before = loaded()
    val draft  = watch(before)
    before.name.set("x")
    before.people.removeAt(0)
    before.people.add(contact("new"))
    draft.discard()
    assertEquals(before.name.get, "Anjunar")
    assertEquals(names(before), Seq("Ada", "Grace"))
    assertEquals(draft.entries(Nil), None)
  }

  test("a new record has another identity in every page, and its first row, too") {
    def fresh(): Client = {
      val client = new Client
      client.people.add(contact("first"))
      client
    }
    val before = fresh()
    val draft  = watch(before)
    before.name.set("New")
    before.people(0).phone.set("1")
    val text = draft.entries(Nil).get

    val after = fresh()
    val (own, row) = (after.id.get, after.people(0))
    assertEquals(watch(after).restore(text), Answer.Restored(true))
    assertEquals(after.id.get, own)
    assertEquals(after.name.get, "New")
    assert(after.people(0) eq row)
    assertEquals(names(after), Seq("first"))
    assertEquals(row.phone.get, "1")
    // It is no entry for a record that exists.
    assertEquals(watch(loaded()).restore(text), Answer.Other)
  }

  test("the entries of one record are none for another") {
    val before = loaded()
    val draft  = watch(before)
    before.name.set("x")
    val text  = draft.entries(Nil).get
    val other = loaded()
    other.id.set(UUID.randomUUID())
    assertEquals(watch(other).restore(text), Answer.Other)
    assertEquals(watch(new Client).restore(text), Answer.Other)
    assertEquals(other.name.get, "Anjunar")
  }

  test("where someone else has saved the record, nothing is changed until the user takes the entries over") {
    val before = loaded()
    val draft  = watch(before)
    before.name.set("Mine")
    before.people(0).phone.set("mine")
    before.people(1).phone.set("mine")
    before.people.add(contact("my own"))
    val text = draft.entries(Nil).get

    // Another name and note, Grace is gone, and there is somebody new.
    val after = loaded(version = 4)
    after.name.set("Theirs")
    after.note.set(Some("theirs"))
    after.people.removeAt(1)
    after.people.add(contact("Barbara"))
    val next = watch(after)
    assertEquals(next.restore(text), Answer.Changed)
    assertEquals(after.name.get, "Theirs")
    assertEquals(next.entries(Nil), None)

    assert(next.takeOver(text))
    assertEquals(after.name.get, "Mine")
    assertEquals(after.note.get, Some("theirs"))
    assertEquals(after.version.get, 4L)
    assertEquals(names(after), Seq("Ada", "my own", "Barbara"))
    assertEquals(after.people(0).phone.get, "mine")
  }

  test("what was saved before the page ended is no entry any more") {
    val before = loaded()
    val draft  = watch(before)
    before.name.set("Saved")
    before.version.set(4)
    val text  = draft.entries(Nil).get
    val after = loaded(version = 4)
    after.name.set("Saved")
    assertEquals(watch(after).restore(text), Answer.Known)
    draft.saved()
    assertEquals(draft.entries(Nil), None)
  }

  test("a password is in nothing that leaves the page") {
    val before = loaded()
    before.password.set("old secret")
    val draft = watch(before)
    before.password.set("new secret")
    before.people(0).phone.set("private")
    val secrets = Seq(
      Seq(FormField(classOf[Client], "password")),
      Seq(FormField(classOf[Client], "people"), FormField(classOf[Contact], "phone"))
    )
    val all = draft.entries(Nil).get
    assert(all.contains("new secret") && all.contains("old secret") && all.contains("private"))
    before.name.set("x")
    val text = draft.entries(secrets).get
    assert(!text.contains("secret") && !text.contains("private"), text)
    before.name.set("Anjunar")
    assertEquals(draft.entries(secrets.take(1) :+ Seq(FormField(classOf[Client], "people"))), None)
  }

  test("a release that adds a field and removes one takes the rest") {
    val before = loaded()
    val draft  = watch(before)
    before.name.set("Mine")
    val text  = draft.entries(Nil).get
    before.note.set(Some("gone with the field"))
    val more  = draft.entries(Nil).get

    def later() = {
      val client = new LaterClient
      client.id.set(id)
      client.version.set(3)
      client.name.set("Anjunar")
      client.people.addAll(Seq(contact("Ada", ada), contact("Grace", grace)))
      client
    }
    val after = later()
    assertEquals(watch(after).restore(text), Answer.Restored(true))
    assertEquals((after.name.get, after.city.get), ("Mine", "Hamburg"))
    val other = later()
    assertEquals(watch(other).restore(more), Answer.Restored(false))
    assertEquals(other.name.get, "Mine")
  }

  test("a model without an identity is compared by what is in it") {
    val before = new Options
    before.color.set("red")
    val draft = watch(before)
    before.size.set(4)
    val text  = draft.entries(Nil).get
    // What a form shows until the settings are loaded, and then these.
    assertEquals(watch(new Options).restore(text), Answer.Changed)
    val after = new Options
    after.color.set("red")
    assertEquals(watch(after).restore(text), Answer.Restored(true))
    assertEquals(after.size.get, 4)
  }

  test("a model that the mapper cannot write is left alone") {
    assertEquals(forms.watch(new Strange, summon[TypeToken[Strange]]).flatMap(_.entries(Nil)), None)
  }
}
