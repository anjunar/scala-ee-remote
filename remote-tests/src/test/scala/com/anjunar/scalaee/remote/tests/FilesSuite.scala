package com.anjunar.scalaee.remote.tests

import munit.FunSuite

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*

/** Files there and back over HTTP, for the page's owner and for others (docs/ARCHITECTURE.md 7.5). */
class FilesSuite extends FunSuite {
  private var server: TestServer = null.asInstanceOf[TestServer]
  private var directory: Path    = null.asInstanceOf[Path]

  override def beforeAll(): Unit = {
    directory = Files.createTempDirectory("scala-ee-remote-test")
    server = new TestServer(0, closed = _.setGrace(1.second).setDirectory(directory).setMaxFilesSize(5000000))
  }
  override def afterAll(): Unit = {
    server.stop()
    assertEquals(waiting, 0)
    Files.delete(directory)
  }

  private def waiting: Int = { val files = Files.list(directory); try files.count.toInt finally files.close() }

  private def visitor(user: String): Visitor = {
    val visitor = new Visitor(server.address)
    val _       = visitor.get(s"/login?user=$user")
    visitor
  }

  private def eventually(what: => Boolean): Unit = {
    val until = System.nanoTime + 5000000000L
    while (!what) {
      assert(System.nanoTime < until, "It did not come true.")
      Thread.sleep(20)
    }
  }

  private def offered(line: Visitor#Line, id: String): String = {
    line.click(id)
    """\[14,"([^"]*)"\]""".r.findFirstMatchIn(line.expectBatch("[14,")).get.group(1)
  }

  private def field(line: Visitor#Line): String = """"data-remote-upload","([^"]*)"""".r.findFirstMatchIn(line.expectBatch("data-remote-upload")).get.group(1)

  test("a file goes to the owner of the page, once, and is not shown") {
    val ada  = visitor("ada")
    val line = ada.open("/files")
    field(line)
    val at = offered(line, "report")
    assert(at.startsWith("/_remote/app/file/"), at)
    for (other <- Seq(new Visitor(server.address), visitor("bob"), visitor("ada"))) assert(Set(403, 404)(other.get(at).statusCode))
    assertEquals(ada.send("POST", at).statusCode, 405)

    val file = ada.get(at)
    assertEquals(file.statusCode, 200)
    assertEquals(file.body, "Zeile;1\n")
    val headers = Map("Content-Type" -> "text/csv;charset=UTF-8", "X-Content-Type-Options" -> "nosniff", "Cache-Control" -> "no-store", "Content-Length" -> "8")
    for ((name, value) <- headers) assertEquals(file.headers.firstValue(name).get.replace("; ", ";"), value, name)
    assertEquals(
      file.headers.firstValue("Content-Disposition").get,
      "attachment; filename=\"Bericht M_rz 2026 (1).csv\"; filename*=UTF-8''Bericht%20M%C3%A4rz%202026%20%281%29.csv"
    )
    assertEquals(ada.get(at).statusCode, 404)
  }

  test("a file is written while it is loaded, and one that cannot be says so") {
    val ada  = visitor("ada")
    val line = ada.open("/files")
    field(line)
    assertEquals(ada.get(offered(line, "long")).body.length, TestFiles.Row.length * 100000)
    // One at a time: whoever asks again and again does not make it be written as often.
    val slow  = offered(line, "slow")
    val first = java.util.concurrent.CompletableFuture.supplyAsync(() => ada.get(slow))
    TestFiles.writing.acquire()
    assertEquals(ada.get(slow).statusCode, 409)
    TestFiles.goingOn.release()
    assertEquals(first.get().body, "slow")
    assertEquals(ada.get(slow).statusCode, 404)
    val never = offered(line, "unwritable")
    assertEquals(ada.get(never).statusCode, 500)
    line.expect("failed")
    // The page goes on.
    offered(line, "report")
  }

  test("a file comes to the page, with its name, and is the page's as long as its component") {
    val ada     = visitor("ada")
    val line    = ada.open("/files")
    val to      = field(line)
    val content = ("Name;Mail\n" * 1000).getBytes(UTF_8)
    assertEquals(new Visitor(server.address).upload(to, "a.csv", "text/csv", content).statusCode, 403)
    assertEquals(visitor("bob").upload(to, "a.csv", "text/csv", content).statusCode, 404)
    assertEquals(ada.upload(to, "Kunden März+1.csv", "text/csv", content).statusCode, 204)
    line.expectBatch(s"Kunden März+1.csv text/csv 10000 ${TestFiles.hash(content)}")
    ada.upload(to, "C:\\temp\\..\\evil\u202efdp.csv", "", content)
    line.expectBatch("evilfdp.csv")
    ada.upload(to, "gone.txt", "text/plain", content)
    line.expectBatch("gone.txt text/plain")
    eventually(waiting == 2)
    // What the page's handler throws is a failure like another.
    ada.upload(to, "fail.txt", "text/plain", content)
    line.expect("failed")
    line.click("hide")
    eventually(waiting == 0)
    assertEquals(ada.upload(to, "late.csv", "text/csv", content).statusCode, 404)
  }

  test("what does not come tells the page why") {
    val ada  = visitor("ada")
    val line = ada.open("/files")
    val to   = field(line)
    assertEquals(ada.upload(to, "big.csv", "text/csv", Array.emptyByteArray, 3000001).statusCode, 204)
    line.expectBatch("TooLarge(big.csv,3000000)")
    ada.upload(to, "picture.png", "image/png", new Array(100))
    line.expectBatch("NotAccepted(picture.png)")
    ada.upload(to, "short.csv", "text/csv", new Array(100), 200)
    line.expectBatch("Interrupted(short.csv)")
    ada.upload(to, "long.csv", "text/csv", new Array(300000), 200)
    line.expectBatch("Interrupted(long.csv)")
    ada.upload(to, "one.csv", "text/csv", new Array(3000000))
    line.expectBatch("one.csv text/csv 3000000")
    ada.upload(to, "two.csv", "text/csv", new Array(3000000))
    line.expectBatch("TooMuch(two.csv)")
    ada.upload(to, "small.csv", "text/csv", new Array(10))
    line.expectBatch("small.csv text/csv 10")
    assertEquals(ada.get(to).statusCode, 405)
    assertEquals(ada.send("POST", to).statusCode, 400)
    eventually(waiting == 2)
    // The page ends without its browser.
    line.cut()
    eventually(waiting == 0)
  }
}
