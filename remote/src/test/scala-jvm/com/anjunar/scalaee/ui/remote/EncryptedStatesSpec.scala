package com.anjunar.scalaee.ui.remote

import org.scalatest.funsuite.AnyFunSuite

import java.nio.file.Files
import java.util.Base64
import scala.concurrent.duration.DurationInt

/** What a browser keeps of a page, and what it can do with it (16.12). */
class EncryptedStatesSpec extends AnyFunSuite {
  private def secret(char: Char)  = Array.fill(32)(char.toByte)
  private val states              = new EncryptedStates(Seq(secret('a')))

  test("a state is read again by who wrote it, for the same user") {
    val closed = states.close("[\"/\",\"K\u00e4the\"]", Some("ada"))
    assert(states.open(closed, Some("ada")).contains("[\"/\",\"K\u00e4the\"]"))
    assert(states.open(closed, Some("grace")).isEmpty && states.open(closed, None).isEmpty)
    assert(states.open(states.close("x", None), Some("-")).isEmpty)
    assert(new EncryptedStates(Seq(secret('b'))).open(closed, Some("ada")).isEmpty)
    // The same twice looks different.
    assert(states.close("x", None) != states.close("x", None))
  }

  test("what was changed, cut off, too old or never a state is none") {
    val closed = Base64.getDecoder.decode(states.close("[]", None))
    closed.indices.foreach { i =>
      val changed = closed.clone
      changed(i) = (changed(i) ^ 1).toByte
      assert(states.open(Base64.getEncoder.encodeToString(changed), None).isEmpty)
    }
    Seq("", "AAAA", "no base 64!", Base64.getEncoder.encodeToString(closed.take(20))).foreach(text => assert(states.open(text, None).isEmpty))
    assert(new EncryptedStates(Seq(secret('a')), 0.seconds).open(new EncryptedStates(Seq(secret('a')), 0.seconds).close("x", None), None).isEmpty)
  }

  test("a new secret opens what the one before has closed") {
    val closed = states.close("x", None)
    assert(new EncryptedStates(Seq(secret('b'), secret('a'))).open(closed, None).contains("x"))
    assertThrows[IllegalArgumentException](new EncryptedStates(Seq("short".getBytes)))
  }

  test("the first start makes the file with the secret, and the next one has the same") {
    val directory = Files.createTempDirectory("states")
    val file      = directory.resolve("data").resolve("remote.key")
    try {
      val closed = EncryptedStates.in(file).close("x", None)
      assert(EncryptedStates.in(file).open(closed, None).contains("x"))
      if (file.getFileSystem.supportedFileAttributeViews.contains("posix")) assert(Files.getPosixFilePermissions(file).size == 2)
    } finally Seq(file, file.getParent, directory).foreach(Files.deleteIfExists(_))
  }
}
