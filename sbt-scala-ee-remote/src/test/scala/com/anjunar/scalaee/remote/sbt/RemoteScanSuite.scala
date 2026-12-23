package com.anjunar.scalaee.remote.sbt

import munit.FunSuite

/** `remoteCheck` on code that a server cannot run (docs/ARCHITECTURE.md 8.2). */
class RemoteScanSuite extends FunSuite:

  private val from = java.nio.file.Path.of(classOf[fixtures.Page].getProtectionDomain.getCodeSource.getLocation.toURI)

  private val found = RemoteScan.in(Seq(from))._2.filter(_.in.contains(".fixtures"))

  private def in(name: String): Seq[String] = found.filter(_.in == s"com.anjunar.scalaee.remote.sbt.fixtures$name").map(_.what)

  test("the browser's interfaces are found, with the line"):
    val calls = in(".Browserly")
    assert(calls.exists(_.startsWith("org.scalajs.dom.")), calls)
    assert(calls.exists(_.startsWith("scala.scalajs.js.timers")), calls)
    assert(calls.contains("org.scalajs.dom.HTMLImageElement"), calls)
    assert(calls.contains("org.scalajs.dom.Console.log"), calls)
    assert(calls.exists(_.startsWith("scala.scalajs.js.URIUtils")), calls)
    assert(calls.contains("com.anjunar.scalaee.ui.browser.UiEvent.preventDefault"), calls)
    assert(calls.contains("com.anjunar.scalaee.ui.browser.UiEvent.raw"), calls)
    assertEquals(found.find(_.what.endsWith("UiEvent.raw")).map(_.place), Some("Fixtures.scala:15"))

  test("what an object shares is found, variables, reactive values and collections"):
    assertEquals(in(".Cart").sorted, Seq("count", "items", "known", "last", "names", "total"))
    assertEquals(in(".Cart.Open"), Seq("isOpen"))
    assert(found.exists(_.what == "top"), found)

  test("what an object has from a trait is judged as its own"):
    assertEquals(in(".Shelf").sorted, Seq("known", "last", "rows", "visits"))

  test("what belongs to a page, and what never changes, is right"):
    assertEquals(found.filter(one => one.in.contains(".Fine") || one.in.contains(".Page")), Nil)

  test("what is allowed is not told, and what is allowed in vain is"):
    val cart = "com.anjunar.scalaee.remote.sbt.fixtures.Cart"
    val only = found.filter(_.in == cart)
    val (left, useless) = RemoteScan.judge(only, Seq(RemoteAllowed(cart, "last", "one user"), RemoteAllowed(cart, "gone", "it was there once")))
    assertEquals(left.map(_.what).sorted, Seq("count", "items", "known", "names", "total"))
    assertEquals(useless.map(_.what), Seq("gone"))
    val (calls, none) = RemoteScan.judge(found.filter(_.in.endsWith(".Browserly")), Seq(RemoteAllowed(s"${cart.stripSuffix("Cart")}Browserly", "org.scalajs.dom", "never called")))
    assert(calls.nonEmpty && calls.forall(!_.what.startsWith("org.scalajs.dom")), calls)
    assertEquals(none, Nil)
