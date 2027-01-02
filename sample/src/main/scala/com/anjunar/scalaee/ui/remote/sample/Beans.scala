package com.anjunar.scalaee.ui.remote.sample

import com.anjunar.scalaee.annotation.PreDestroy
import com.anjunar.scalaee.cdi.context.{ApplicationScoped, RequestScoped, SessionScoped}
import com.anjunar.scalaee.property.{Property, Subscription}
import com.anjunar.scalaee.reflection.annotation.reflect
import com.anjunar.scalaee.validation.constraints.{Email, NotBlank, Size}

import java.util.concurrent.{ConcurrentSkipListMap, CopyOnWriteArrayList}
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

final case class Customer(id: Int, name: String, mail: String, stars: String = "")

/** What the form edits. */
@reflect final class CustomerForm {
  @NotBlank(message = "A customer has a name.") @Size(max = 40) val name: Property[String] = Property("")
  @Email(message = "That is no mail address.") val mail: Property[String]                  = Property("")
  val stars: Property[String]                                                             = Property("")
}

/** The application's service; in a real one it has the transactions of a database. */
trait Customers {
  def all: Seq[Customer]
  def find(id: Int): Option[Customer]
  def save(customer: Customer): Unit
}

@ApplicationScoped class StoredCustomers extends Customers {
  private val stored = new ConcurrentSkipListMap[Int, Customer]
  Seq("Ada" -> "ada@example.org", "Grace" -> "grace@example.org", "Barbara" -> "").foreach((name, mail) => save(Customer(0, name, mail)))

  def all: Seq[Customer]              = stored.values.asScala.toSeq
  def find(id: Int): Option[Customer] = Option(stored.get(id))
  def save(customer: Customer): Unit = synchronized {
    val id = if (customer.id != 0) customer.id else if (stored.isEmpty) 1 else stored.lastKey + 1
    val _  = stored.put(id, customer.copy(id = id))
  }
}

/** What the office has sold in each quarter. Whoever shows it hears of each sale, in the thread of who sells. */
final case class Sales(quarter: String, sold: Int, planned: Int)

trait SalesBook {
  def all: Seq[Sales]
  def sell(quarter: String, pieces: Int): Unit
  def onSale(listener: () => Unit): Subscription
}

@ApplicationScoped class StoredSales extends SalesBook {
  private val listeners      = new CopyOnWriteArrayList[() => Unit]
  @volatile private var kept = Vector(Sales("Q1", 42, 40), Sales("Q2", 55, 50), Sales("Q3", 38, 60), Sales("Q4", 12, 70))

  def all: Seq[Sales] = kept
  def sell(quarter: String, pieces: Int): Unit = {
    synchronized { kept = kept.map(one => if (one.quarter == quarter) one.copy(sold = one.sold + pieces) else one) }
    listeners.forEach(_())
  }
  def onSale(listener: () => Unit): Subscription = {
    listeners.add(listener)
    Subscription.onClose { val _ = listeners.remove(listener) }
  }
}

/** One for each page, for as long as that is open. */
trait Visit {
  def number: Int
}

@RequestScoped class OpenVisit extends Visit {
  private val own             = OpenVisit.begun.incrementAndGet()
  def number: Int             = own
  @PreDestroy def end(): Unit = { val _ = OpenVisit.ended.incrementAndGet() }
}

object OpenVisit {
  val begun = new AtomicInteger
  val ended = new AtomicInteger
}

/** One for each browser that is signed in: what all of its pages share. */
trait Notepad {
  def add(line: String): Unit
  def lines: Seq[String]
}

@SessionScoped class SessionNotepad extends Notepad {
  @volatile private var kept  = Vector.empty[String]
  def add(line: String): Unit = synchronized { kept = kept :+ line }
  def lines: Seq[String]      = kept
}
