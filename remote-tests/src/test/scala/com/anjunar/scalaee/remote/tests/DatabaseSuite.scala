package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.orm.ddl.{DdlManager, MigrationOptions}
import com.anjunar.scalaee.orm.sqlite.Sqlite
import com.anjunar.scalaee.orm.sqlite.jdbc.SqliteJdbcSource
import com.anjunar.scalaee.orm.{Database, LoadInBatch, Root, Session, asc}
import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.remote.Remote
import com.anjunar.scalaee.remote.testkit.{RemoteTestKit, TestPage}
import com.anjunar.scalaee.remote.tests.TestPages.{Tag, tag}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.statement.{foreach, when}
import munit.FunSuite

import java.nio.file.Files

final class Guest extends Root { val name: Property[String] = Property("") }

/** A page that asks Scala EE ORM itself (docs/ARCHITECTURE.md 5.3). */
class DatabaseSuite extends FunSuite {

  private def guests(using Session): Seq[Guest] = Session.current.query[Guest].orderBy(_.name.asc).list

  // sbt runs the tests in its own JVM, whose DriverManager knows the driver of an earlier run's class loader only.
  private val _ = new org.sqlite.JDBC

  private def visiting(content: Database => AbstractComponent)(test: TestPage => Unit): Unit = {
    val file     = Files.createTempDirectory("scala-ee-remote").resolve("guests.db")
    val database = new Database(SqliteJdbcSource.file(file), dialect = Sqlite.dialect)
    try {
      new DdlManager(database, Sqlite.ddl).migrate(MigrationOptions(), Reflection.of[Guest])
      val page = RemoteTestKit.open(content(database))
      try test(page)
      finally page.close()
    } finally database.source.close()
  }

  private def book(database: Database): Tag = new Tag("main")({
    val shown    = Property(Seq.empty[String])
    val isSaving = Property(false)
    val seen     = Property("")
    def load(): Unit = shown.set(database.readOnlySession(guests.map(_.name.get)))
    tag("ul") { foreach(shown, identity)(name => tag("li") { text(name) {} }) }
    tag("p", "seen") { text(seen) {} }
    tag("button", "direct") { on("click")(_ => load()); text("direct") {} }
    tag("button", "add") {
      on("click") { _ =>
        isSaving.set(true)
        Remote.later {
          seen.set(s"${isSaving.get} ${Property.inPropagation}")
          database.session { val guest = new Guest; guest.name.set(s"Guest ${guests.size}"); Session.current.save(guest) }
          load()
          isSaving.set(false)
        }
      }
      text(isSaving.map(if (_) "saving" else "add")) {}
    }
    tag("button", "broken") { on("click")(_ => Remote.later(sys.error("expected: work that fails"))); text("broken") {} }
    val isThere = Property(true)
    when(isThere) {
      tag("button", "leave") { on("click") { _ => Remote.later(seen.set("too late")); isThere.set(false) }; text("leave") {} }
    }
  })

  test("what a handler leaves for later may ask the database, and the test waits for it") {
    visiting(book) { page =>
      page.one("#add").click()
      page.one("#add").click()
      assertEquals(page.all("li").map(_.text), Seq("Guest 0", "Guest 1"))
      assertEquals(page.one("#seen").text, "true false")
      assertEquals(page.one("#add").text, "add")
    }
  }

  test("a handler itself may not, and what fails later is a failure of the page's") {
    visiting(book) { page =>
      page.one("#add").click()
      assert(page.failing(page.one("#direct").click()).isInstanceOf[LoadInBatch])
      assertEquals(page.failing(page.one("#broken").click()).getMessage, "expected: work that fails")
      page.one("#add").click()
      assertEquals(page.all("li").size, 2)
    }
  }

  test("nothing is done later for a component that has gone") {
    visiting(book) { page =>
      page.one("#leave").click()
      assertEquals(page.one("#seen").text, "")
    }
  }
}
