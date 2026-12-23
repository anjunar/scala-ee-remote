package com.anjunar.scalaee.remote.sbt.fixtures

import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.ui.browser.UiEvent
import org.scalajs.dom

import scala.collection.mutable
import scala.scalajs.js

/** Code as somebody may write it who had pages in the browser before. */
final class Browserly:
  def title: String                = dom.window.document.title
  def later(): Unit                = { val _ = js.timers.setTimeout(100)(println("late")) }
  def draw(event: UiEvent): Unit   = event.preventDefault()
  def native(event: UiEvent): Any  = event.raw
  def isPicture(any: Any): Boolean = any.isInstanceOf[dom.HTMLImageElement]
  def listen(): Runnable           = new Runnable { def run(): Unit = dom.console.log("inside") }
  def each(names: Seq[String]): Seq[String] = names.map(js.URIUtils.encodeURIComponent)

object Cart:
  var last: String            = ""
  private var count           = 0
  val items                   = ListProperty[String]()
  lazy val total: Property[Int] = Property(0)
  val known                   = mutable.HashMap.empty[String, Int]
  val names                   = new java.util.ArrayList[String]
  def add(): Unit             = count += 1

  object Open:
    var isOpen = false

/** What a trait brings into an object is the object's. */
trait Counted:
  val names                = Vector("a", "b")
  private val limit        = names.size
  protected val rows       = ListProperty[String]()
  private val known        = mutable.HashMap.empty[String, Int]
  var visits               = 0
  private var last         = 0
  def isFull: Boolean      = { last += 1; known.size + visits > limit }

object Shelf extends Counted

var top = 0

/** Nothing of this is wrong. */
object Fine:
  final val Limit      = 10
  val sizes            = Vector(1, 2, 3)
  lazy val words       = Map("a" -> 1)
  private val shared   = new java.util.concurrent.ConcurrentHashMap[String, Int]
  def of(key: String)  = shared.getOrDefault(key, Limit)
  enum Colour { case Red, Green }
  final case class Row(name: String)

trait Rules[C]:
  val everyone: C => Boolean     = _ => true
  protected val nobody: C => Boolean = _ => false
  private val few                = Set(1, 2)
  final def allows(count: Int)   = few(count)
object FineRules extends Rules[String]

final class Page:
  private var count      = 0
  val rows               = ListProperty[String]()
  private object Windows { var open = 0 }
  def next(event: UiEvent): Int = { count += 1; Windows.open += 1; if event.isPrevented then 0 else count }
