package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.remote.FileUpload.{accept, fileUpload, maxSize, multiple}
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.remote.{FileUpload, RemoteFiles}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.component.AbstractComponent.own
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.statement.{foreach, when}

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.Semaphore

/** Files there and back (docs/ARCHITECTURE.md 7.5). */
object TestFiles {
  final val Row = "a row of a long table\n"

  /** Whether the slow file is on its way, and whether it may come to an end. */
  val writing, goingOn = new Semaphore(0)

  def hash(bytes: Array[Byte]): String = HexFormat.of.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 8)

  def main: Tag = new Tag("main")({
    val taken  = ListProperty[String]()
    val shown  = Property(true)
    val steps  = Property(0)
    val status = Property("")

    button("report")(RemoteFiles.current.download("Bericht März 2026 (1).csv", "text/csv; charset=UTF-8", "Zeile;1\n".getBytes(UTF_8)))
    button("long")(RemoteFiles.current.download("long.txt", "text/plain")(out => (1 to 100000).foreach(_ => out.write(Row.getBytes(UTF_8)))))
    button("slow")(RemoteFiles.current.download("slow.txt", "text/plain") { out =>
      writing.release()
      goingOn.acquire()
      out.write("slow".getBytes(UTF_8))
    })
    button("unwritable")(RemoteFiles.current.download("never.txt", "text/plain")(_ => throw new IllegalStateException("expected: a file that cannot be written")))
    button("hide")(shown.set(!shown.get))
    tag("p", "status") { text(status) {} }
    tag("p", "steps") { text(steps.map(_.toString)) {} }
    tag("ul", "taken") { foreach(taken)(line => tag("li") { text(line) {} }) }
    when(shown) {
      val _ = fileUpload { file =>
        if (file.name == "fail.txt") throw new IllegalStateException("expected: a file that nobody can read")
        taken.add(s"${file.name} ${file.contentType} ${file.size} ${hash(file.bytes)}")
        if (file.name == "gone.txt") file.delete()
      } {
        summon[FileUpload].setAttribute("id", "choose")
        accept(".csv", "text/*")
        multiple()
        maxSize(3000000)
        own(summon[FileUpload].problem.observe(problem => status.set(problem.fold("")(_.toString))))
        own(summon[FileUpload].progress.observe(progress => if (progress.nonEmpty) steps.set(steps.get + 1)))
      }
    }
  })

  private def button(id: String)(does: AbstractComponent ?=> Unit)(using AbstractComponent): Tag =
    tag("button", id, "type" -> "button") {
      on("click") { _ => does }
      text(id) {}
    }
}
