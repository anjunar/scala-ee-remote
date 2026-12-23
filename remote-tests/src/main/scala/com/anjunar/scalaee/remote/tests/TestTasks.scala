package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.remote.PageRequest
import com.anjunar.scalaee.remote.tests.TestPages.tag
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.control.data.{RemoteListProperty, RemoteLoader, RemotePage, RemoteSort}
import com.anjunar.scalaee.ui.control.table.TableColumn.*
import com.anjunar.scalaee.ui.control.table.TableView.*
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text

import java.nio.file.Files
import java.sql.{Connection, DriverManager}
import java.util.concurrent.{ArrayBlockingQueue, ConcurrentHashMap}
import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}
import scala.language.unsafeNulls

/** A table over a database, SQLite's, with more rows than anybody holds in memory: `/tasks` has 100,000 of them, and
  * `/tasks?500000` as many as it says. Every handler asks the database itself, in the page's turn.
  */
object TestTasks {
  final class Task(val id: Int, val title: String, val due: String, val done: Boolean)

  final case class Asked(offset: Int, limit: Int, by: Seq[RemoteSort])

  /** The tasks of one database, which is made when it is asked for the first time and gone with the server. */
  private final class Tasks(count: Int) {
    private val file = Files.createTempFile("remote-tasks", ".db")
    file.toFile.deleteOnExit()
    private val connections = new ArrayBlockingQueue[Connection](8)

    locally {
      val all = connect()
      all.setAutoCommit(false)
      val _      = all.createStatement().execute("create table task (id integer primary key, title text not null, due text not null, done integer not null)")
      val insert = all.prepareStatement("insert into task values (?, ?, ?, ?)")
      (1 to count).foreach { id =>
        insert.setInt(1, id)
        insert.setString(2, f"Task $id%07d")
        insert.setString(3, f"${2026 + id % 3}-${id % 12 + 1}%02d-${id % 28 + 1}%02d")
        insert.setInt(4, id % 2)
        insert.addBatch()
        if (id % 10000 == 0) { val _ = insert.executeBatch() }
      }
      val _ = insert.executeBatch()
      val _ = all.createStatement().execute("create index by_title on task (title)")
      all.commit()
      all.close()
      (1 to 8).foreach(_ => connections.add(connect()))
    }

    private def connect(): Connection = DriverManager.getConnection(s"jdbc:sqlite:$file")

    def page(asked: Asked): RemotePage[Task, Asked] = {
      val connection = connections.take()
      try {
        val by        = asked.by.collect { case RemoteSort("title", ascending) => s"title ${if (ascending) "asc" else "desc"}" } :+ "id"
        val statement = connection.prepareStatement(s"select id, title, due, done from task order by ${by.mkString(", ")} limit ? offset ?")
        try {
          statement.setInt(1, asked.limit)
          statement.setInt(2, asked.offset)
          val found = statement.executeQuery()
          val tasks = mutable.ArrayBuffer.empty[Task]
          while (found.next()) tasks += new Task(found.getInt(1), found.getString(2), found.getString(3), found.getInt(4) != 0)
          val total = connection.createStatement().executeQuery("select count(*) from task")
          val _     = total.next()
          RemotePage(tasks.toSeq, offset = Some(asked.offset), nextQuery = None, totalCount = Some(total.getInt(1)), hasMore = Some(asked.offset + tasks.size < total.getInt(1)))
        } finally statement.close()
      } finally { val _ = connections.add(connection) }
    }
  }

  private val databases = new ConcurrentHashMap[Int, Tasks]

  def main(page: PageRequest): AbstractComponent = {
    val count = page.address.dropWhile(_ != '?').drop(1).toIntOption.getOrElse(100000)
    val tasks = databases.computeIfAbsent(count, new Tasks(_))
    new TestPages.Tag("main")({
      val queries = Property(0)
      tag("p", "asked") { text(queries.map(_.toString)) {} }
      val source = RemoteListProperty[Task, Asked](
        loader = RemoteLoader { asked =>
          queries.set(queries.get + 1)
          Future.successful(tasks.page(asked))
        },
        initialQuery = Asked(0, 50, Nil),
        executionContext = ExecutionContext.parasitic,
        sortUpdater = Some((asked, by) => asked.copy(offset = 0, by = by)),
        rangeQueryUpdater = Some((asked, offset, limit) => asked.copy(offset = offset, limit = limit))
      )
      val table = tableView[Task](source) {
        rowKey = _.id
        column[Task, String]("Title") { sortable = true; sortKey = "title"; prefWidth = 280; cell { task => text(task.title) {} } }
        column[Task, String]("Due") { prefWidth = 160; cell { task => text(task.due) {} } }
        column[Task, String]("Done") { prefWidth = 100; cell { task => text(if (task.done) "yes" else "no") {} } }
      }
      Seq("middle" -> count / 2, "end" -> (count - 1)).foreach { (id, row) =>
        tag("button", id, "type" -> "button") { on("click") { _ => table.scrollTo(row) }; text(id) {} }
      }
    })
  }
}
