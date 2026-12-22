package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.remote.internal.PageStates.Reading

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.util.Base64
import scala.concurrent.duration.*

class PageStatesSuite extends munit.FunSuite {
  private val secret = "a secret of thirty-two characters".getBytes(UTF_8)
  private val other  = "another secret of as many characters".getBytes(UTF_8)
  private var time   = 1000000L
  private val state  = PageState("/crm/customers/5", Seq("form client" -> "{\"name\":\"Müller 🦊\"}", "search\u00012" -> ""))

  private def states(secrets: Seq[Array[Byte]] = Seq(secret), application: String = "crm") = new PageStates(application, secrets, 1.day, () => time)

  test("what was sealed is read again, by its user, and nobody sees what is in it") {
    val text = states().sealer(Some("ada")).seal(state)
    assertEquals(states().read(text, Some("ada")), Reading.Found(state))
    assert(text.matches("[A-Za-z0-9_-]+"), text)
    val bytes = new String(Base64.getUrlDecoder.decode(text), UTF_8)
    assert(!bytes.contains("client") && !bytes.contains("ada"))
    assertEquals(states().read(states().sealer(None).seal(state), None), Reading.Found(state))
    val some = state.copy(entries = state.entries.take(1), isAll = false)
    assertEquals(states().read(states().sealer(None).seal(some), None), Reading.Found(some))
  }

  test("it is of no use to anybody else, and too old after its time") {
    val text = states().sealer(Some("ada")).seal(state)
    assertEquals(states().read(text, Some("eve")), Reading.Foreign)
    assertEquals(states().read(text, None), Reading.Foreign)
    assertEquals(states().read(states().sealer(None).seal(state), Some("-")), Reading.Foreign)
    assertEquals(states(application = "shop").read(text, Some("ada")), Reading.Lost)
    time += 1.day.toMillis - 1
    assertEquals(states().read(text, Some("ada")), Reading.Found(state))
    time += 1
    assertEquals(states().read(text, Some("ada")), Reading.Lost)
  }

  test("one that somebody has changed is no state") {
    val text  = states().sealer(None).seal(state)
    val bytes = Base64.getUrlDecoder.decode(text)
    for (index <- bytes.indices) {
      val changed = bytes.clone()
      changed(index) = (changed(index) ^ 1).toByte
      assertEquals(states().read(Base64.getUrlEncoder.encodeToString(changed), None), Reading.Lost, index)
    }
    for (text <- Seq("", "a", "%%%", "AAAA", text.dropRight(4), text.take(20))) assertEquals(states().read(text, None), Reading.Lost, text)
  }

  test("a secret that has been replaced still opens what it closed, for as long as it is named") {
    val text = states().sealer(None).seal(state)
    assertEquals(states(Seq(other, secret)).read(text, None), Reading.Found(state))
    assertEquals(states(Seq(other)).read(text, None), Reading.Lost)
    assertEquals(states(Seq(secret)).read(states(Seq(other, secret)).sealer(None).seal(state), None), Reading.Lost)
  }

  test("no two are alike, not of one page and not of two") {
    val sealer = states().sealer(None)
    val all    = Seq.fill(20)(sealer.seal(state)) ++ Seq.fill(20)(states().sealer(None).seal(state))
    assertEquals(all.distinct.size, 40)
    all.foreach(text => assertEquals(states().read(text, None), Reading.Found(state)))
  }

  test("the first start makes the file with the secret, and the others read it") {
    val directory = Files.createTempDirectory("scala-ee-remote")
    val file      = directory.resolve("data").resolve("remote.secret")
    try {
      val made = PageStates.secretIn(file)
      assert(made.length >= PageStates.SecretLength)
      assertEquals(PageStates.secretIn(file).toSeq, made.toSeq)
      Files.writeString(file, "short")
      intercept[IllegalArgumentException](PageStates.secretIn(file))
    } finally {
      Files.deleteIfExists(file)
      Files.deleteIfExists(file.getParent)
      val _ = Files.deleteIfExists(directory)
    }
  }
}
