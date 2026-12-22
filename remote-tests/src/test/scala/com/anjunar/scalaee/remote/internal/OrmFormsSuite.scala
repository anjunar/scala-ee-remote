package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.json.mapper.JsonMapper
import com.anjunar.scalaee.json.mapper.spi.{AccessControl, EntityResolver, ReferenceRequest, Resolution}
import com.anjunar.scalaee.json.mapper.time.javaTime
import com.anjunar.scalaee.orm.json.OrmJson
import com.anjunar.scalaee.orm.{Entity, Ref, Root}
import com.anjunar.scalaee.property.{ListProperty, Property, SetProperty}
import com.anjunar.scalaee.reflection.{Reflection, TypeToken}
import com.anjunar.scalaee.ui.forms.FormDraft
import com.anjunar.scalaee.ui.forms.FormDraft.Answer

import java.time.LocalDate
import java.util.UUID

final class Person extends Root { val name: Property[String] = Property("") }

final class Invoice extends Root {
  val customer: Property[Ref[Person]]  = Property(Ref.empty[Person])
  val date: Property[Option[LocalDate]] = Property(None)
  val lines: ListProperty[InvoiceLine] = ListProperty()
}

final class InvoiceLine extends Entity {
  val text: Property[String]           = Property("")
  val price: Property[BigDecimal]      = Property(BigDecimal(0))
  val seller: Property[Ref[Person]]    = Property(Ref.empty[Person])
  val labels: SetProperty[InvoiceLabel] = SetProperty()
}

final class InvoiceLabel extends Entity { val name: Property[String] = Property("") }

/** Forms over entities of Scala EE ORM, with the mapper that the README has for them. */
class OrmFormsSuite extends munit.FunSuite {

  private object References extends EntityResolver {
    private val root = Reflection.of[Root]
    def resolve(requests: Seq[ReferenceRequest]): Seq[Resolution] = requests.map { request =>
      if (request.held.nonEmpty) Resolution.Existing(request.held.get)
      else if (request.actual.isSubclassOf(root)) Resolution.Existing(Ref[Root](request.id.asInstanceOf[UUID]))
      else Resolution.New
    }
  }

  private val forms =
    new JsonForms(OrmJson.configureClient(JsonMapper.builder.access(AccessControl.permitAll).javaTime()).resolver(References).build())

  private def watch(model: Invoice): FormDraft = forms.watch(model, summon[TypeToken[Invoice]]).get

  private val (id, ada, grace, first, second) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())

  private def line(text: String, seller: UUID, id: UUID = UUID.randomUUID()): InvoiceLine = {
    val line = new InvoiceLine
    line.id.set(id)
    line.text.set(text)
    line.seller.set(Ref[Person](seller))
    line
  }

  private def stored(version: Long = 4): Invoice = {
    val invoice = new Invoice
    invoice.id.set(id)
    invoice.version.set(version)
    invoice.customer.set(Ref[Person](ada))
    invoice.lines.addAll(Seq(line("one", ada, first), line("two", ada, second)))
    invoice
  }

  private def edit(invoice: Invoice): Unit = {
    invoice.customer.set(Ref[Person](grace))
    invoice.date.set(Some(LocalDate.of(2026, 12, 22)))
    invoice.lines(1).price.set(BigDecimal("19.90"))
    invoice.lines(1).seller.set(Ref.empty[Person])
    invoice.lines.add(line("three", grace))
    val label = new InvoiceLabel
    label.name.set("urgent")
    invoice.lines(2).labels.add(label)
  }

  private def shown(invoice: Invoice): Seq[Any] =
    Seq(invoice.id.get, invoice.version.get, invoice.customer.get.id, invoice.date.get) ++
      invoice.lines.snapshot.flatMap(line => Seq(line.id.get, line.text.get, line.price.get, line.seller.get.id, line.labels.snapshot.map(_.name.get).toSet))

  test("an entity as the database has it has no entries") {
    assertEquals(watch(stored()).entries(Nil), None)
  }

  test("references, new rows and what is in them come back") {
    val invoice = stored()
    val draft   = watch(invoice)
    edit(invoice)
    val text = draft.entries(Nil).get
    val next = stored()
    assertEquals(watch(next).restore(text), Answer.Restored(true))
    assertEquals(shown(next), shown(invoice))
  }

  test("a new entity, which has an identity of its own in every page, is still the new one") {
    val invoice = new Invoice
    val draft   = watch(invoice)
    edit2(invoice)
    val next  = new Invoice
    val made  = next.id.get
    val again = watch(next)
    assertEquals(again.restore(draft.entries(Nil).get), Answer.Restored(true))
    assertEquals(shown(next).drop(1), shown(invoice).drop(1))
    assertEquals(next.id.get, made)
    assertEquals(watch(stored()).restore(draft.entries(Nil).get), Answer.Other)
  }

  private def edit2(invoice: Invoice): Unit = {
    invoice.customer.set(Ref[Person](grace))
    invoice.lines.addAll(Seq(line("one", ada), line("two", grace)))
  }

  test("someone else has saved it: the entries wait, and go into what is there now") {
    val invoice = stored()
    val draft   = watch(invoice)
    edit(invoice)
    val text = draft.entries(Nil).get
    val next = stored(version = 5)
    next.lines(0).text.set("theirs")
    val before = shown(next)
    val again  = watch(next)
    assertEquals(again.restore(text), Answer.Changed)
    assertEquals(shown(next), before)
    assert(again.takeOver(text))
    assertEquals(next.version.get, 5L)
    assertEquals(next.lines.snapshot.map(_.text.get), Vector("theirs", "two", "three"))
    assertEquals(next.customer.get.id, Some(grace))
  }

  test("what was saved is no entry any more") {
    val invoice = stored()
    val draft   = watch(invoice)
    edit(invoice)
    val text = draft.entries(Nil).get
    val saved = stored(version = 5)
    val _     = watch(saved).takeOver(text)
    assertEquals(watch(saved).restore(text), Answer.Known)
  }
}
