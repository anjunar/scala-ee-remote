package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.property.{computed, ListProperty, Property}
import com.anjunar.scalaee.remote.tests.TestPages.tag
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.control.calendar.Calendar
import com.anjunar.scalaee.ui.control.data.{RemoteListProperty, RemoteLoader, RemotePage}
import com.anjunar.scalaee.ui.control.table.TableColumn.*
import com.anjunar.scalaee.ui.control.table.TableView.*
import com.anjunar.scalaee.ui.control.table.forms.TableComboBoxCell.comboBoxCell
import com.anjunar.scalaee.ui.control.virtuallist.VirtualListView
import com.anjunar.scalaee.ui.forms.ComboBox
import com.anjunar.scalaee.ui.html.EventDsl.on
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.viewport.Viewport
import com.anjunar.scalaee.ui.viewport.Viewport.{WindowConf, WindowPlacement}

import java.time.{LocalDate, YearMonth}
import scala.concurrent.duration.*
import scala.concurrent.{ExecutionContext, Promise}

/** Tables, lists and windows, whose rows are on the server and whose gestures are in the browser: `/tables`, `/rows` for
  * rows of their own heights, `/grown` and `/boxed` for a table as high as its rows, which the window scrolls or a box
  * below a header, `/list`, `/windows` and `/editors`.
  */
object TestTables {

  // What of an application's style sheet the controls need to be where they belong.
  private[tests] val Styles =
    """body { margin: 8px; font: 14px/20px sans-serif }
      |.ui-table-view { display: flex; flex-direction: column; box-sizing: border-box; height: 400px; width: 640px; max-width: 100% }
      |#box { height: 400px }
      |.grown :is(.ui-table-view, .ui-table-body-wrapper, .ui-table-viewport) { height: auto; overflow: visible }
      |#boxed { height: calc(100vh - 100px); margin-top: 60px; overflow: auto }
      |.ui-table-body-wrapper { position: relative; flex: 1 1 auto; min-height: 0; overflow: hidden }
      |.ui-table-viewport { width: 100%; height: 100%; overflow: auto }
      |.ui-table-header-cell { display: flex; align-items: center; box-sizing: border-box; position: relative; padding: 0 8px; overflow: hidden; white-space: nowrap }
      |.ui-table-cell { box-sizing: border-box; padding: 6px 8px; overflow: hidden }
      |.ui-table-row-selected { background: #cde }
      |.ui-table-view:focus .ui-table-row-focused { outline: 2px solid #06c; outline-offset: -2px }
      |.scalajs-ui-viewport { position: relative; min-height: 700px }
      |.scalajs-ui-viewport-overlay { position: fixed; background: #fff; border: 1px solid #888; box-sizing: border-box }
      |.ui-window { display: flex; flex-direction: column; background: #fff; border: 1px solid #888; box-sizing: border-box; max-width: calc(100vw - 16px); max-height: calc(100vh - 16px) }
      |.ui-window.is-hidden { display: none }
      |.ui-window__surface { display: flex; flex-direction: column; flex: 1 1 auto; min-height: 0 }
      |.ui-window__header { display: flex; flex: 0 0 38px; justify-content: space-between; cursor: move; background: #eee }
      |.ui-window__container { flex: 1 1 auto; overflow: auto }
      |.ui-window__handle--se { position: absolute; right: -12px; bottom: -12px; width: 12px; height: 12px }
      |""".stripMargin

  private def page(content: AbstractComponent ?=> Unit): AbstractComponent = new TestPages.Tag("main")({
    val _ = Viewport.viewport { content }
  })

  def of(kind: String): AbstractComponent = kind match {
    case "tables"  => page(people(rowsOfOneHeight = true))
    case "rows"    => page(people(rowsOfOneHeight = false))
    case "grown"   => page(tag("section", attributes = "class" -> "grown") { people(rowsOfOneHeight = false) })
    case "boxed"   => page(tag("section", "boxed", "class" -> "grown") { people(rowsOfOneHeight = false) })
    case "list"    => page(list())
    case "windows" => page(windows())
    case _         => page(editors())
  }

  final class Person(val number: Int) {
    val name: String = s"Person $number"
    val town: String = Vector("Hamburg", "Berlin", "Kiel")(number % 3)
    val note: String = "note " * (number % 7 * 6 + 1)
  }

  /** 5000 people of whom the page asks for 50 at a time, and gets them after a moment. */
  private def source(asked: Property[Int])(using component: AbstractComponent): RemoteListProperty[Person, (Int, Int)] = {
    val environment = component.environment
    RemoteListProperty[Person, (Int, Int)](
      loader = RemoteLoader { (index, limit) =>
        val answer = Promise[RemotePage[Person, (Int, Int)]]()
        val _      = environment.dispatcher.schedule(30.millis) {
          asked.set(asked.get + 1)
          val _ = answer.trySuccess(RemotePage(
            items = (index until math.min(5000, index + limit)).map(new Person(_)),
            offset = Some(index), nextQuery = None, totalCount = Some(5000), hasMore = Some(index + limit < 5000)
          ))
        }
        answer.future
      },
      initialQuery = (0, 50),
      executionContext = ExecutionContext.parasitic,
      rangeQueryUpdater = Some((_, index, limit) => (index, limit))
    )
  }

  private def people(rowsOfOneHeight: Boolean)(using AbstractComponent): Unit = {
    val asked = Property(0)
    tag("p", "asked") { text(asked.map(_.toString)) {} }
    val table = tableView[Person](source(asked)) {
      tableMenuButtonVisible = true
      variableRowHeight = !rowsOfOneHeight
      rowKey = _.number
      column[Person, String]("Number") { prefWidth = 100; cell { person => text(person.number.toString) {} } }
      column[Person, String]("Name") { prefWidth = 180; cell { person => text(person.name) {} } }
      column[Person, String]("Town") { prefWidth = 160; cell { person => text(person.town) {} } }
      column[Person, String]("Note") { prefWidth = 260; cell { person => text(if (rowsOfOneHeight) "short" else person.note) {} } }
    }
    tag("p", "widths") {
      text(computed(table.visibleLeafColumns().map(column => s"${column.text} ${column.widthProperty().round}").mkString(", "))) {}
    }
    tag("p", "selected") { text(table.selectedIndexProperty.map(_.toString)) {} }
    tag("button", "go", "type" -> "button") { on("click") { _ => table.scrollTo(3000) }; text("to 3000") {} }
    tag("button", "fit", "type" -> "button") { on("click") { _ => val _ = table.autoFitColumn(table.visibleLeafColumns.get(1)) }; text("fit") {} }
  }

  private def list()(using AbstractComponent): Unit = {
    val asked = Property(0)
    var go    = () => ()
    tag("p", "asked") { text(asked.map(_.toString)) {} }
    tag("section", "box") {
      val list = VirtualListView.virtualList[Person](source(asked)) {
        VirtualListView.cellRenderer_=[Person]((person, index) => text(if (person == null) s"loading $index" else s"${person.name}: ${person.note}") {})
      }
      go = () => list.scrollTo(3000)
    }
    tag("button", "go", "type" -> "button") { on("click") { _ => go() }; text("to 3000") {} }
  }

  private def windows()(using AbstractComponent): Unit = {
    val places = Property("")
    var conf: WindowConf | Null = null
    tag("p", "place") { text(places) {} }
    tag("button", "open", "type" -> "button") {
      on("click") { _ =>
        val made = WindowConf("Offer", placement = WindowPlacement.Centered) {
          tag("input", "in-window") {}
        }
        conf = made
        val _ = Viewport.addWindow(made)
        def tell(): Unit = places.set(Seq(made.leftPx, made.topPx, made.widthProperty, made.heightProperty).map(_.get.round).mkString(" "))
        Seq(made.leftPx, made.topPx, made.widthProperty, made.heightProperty).foreach(value => { val _ = value.observe(_ => tell()) })
      }
      text("open") {}
    }
    val lines = Property(1)
    tag("button", "open-fitting", "type" -> "button") {
      on("click") { _ =>
        val _ = Viewport.addWindow(WindowConf("Fits", placement = WindowPlacement.Centered, autoHeight = true) {
          tag("button", "more", "type" -> "button") { on("click") { _ => lines.set(lines.get + 10) }; text("more") {} }
          tag("p", "lines", "style" -> "white-space: pre") { text(lines.map(count => "line\n" * count)) {} }
        })
      }
      text("open one that fits") {}
    }
    tag("button", "to-corner", "type" -> "button") {
      on("click") { _ => if (conf != null) { conf.nn.leftPx.set(10); conf.nn.topPx.set(20) } }
      text("to the corner") {}
    }
  }

  final class Row(name: String) {
    val called: Property[String]    = Property(name)
    val isActive: Property[Boolean] = Property(false)
    val role: Property[String]      = Property("author")
    val shelf: Property[String]     = Property("Backlog")
    val age: Property[Int]          = Property(42)
  }

  private def editors()(using AbstractComponent): Unit = {
    val rows = Vector(new Row("Ada"), new Row("Bea"))
    rows.zipWithIndex.foreach { (row, index) =>
      tag("p", s"row-$index") {
        text(computed(s"${row.called()} ${row.isActive()} ${row.role()} ${row.shelf()} ${row.age()}")) {}
      }
    }
    val _ = tableView[Row](ListProperty(rows*)) {
      editable = true
      tableMenuButtonVisible = true
      rowHeight = 40
      column[Row, String]("Name") { prefWidth = 120; cellValueFactory = _.value.called; textFieldCell() }
      column[Row, Boolean]("Active") { prefWidth = 100; cellValueFactory = _.value.isActive; checkBoxCell }
      column[Row, String]("Role") { prefWidth = 120; cellValueFactory = _.value.role; choiceBoxCell(ListProperty("author", "editor", "owner")) }
      column[Row, String]("Shelf") { prefWidth = 140; cellValueFactory = _.value.shelf; comboBoxCell(ListProperty("Backlog", "Archive")) }
      column[Row, Int]("Age") {
        prefWidth = 100
        cellValueFactory = _.value.age
        convertingTextFieldCell(text => text.toIntOption.toRight("A whole number"))
      }
    }
    val fruit = ComboBox.comboBox[String]("fruit", standalone = true) { ComboBox.items = (1 to 200).map(number => s"Fruit $number") }
    tag("p", "fruit") { text(computed(fruit.selectionProperty().snapshot.mkString(" "))) {} }
    val date = LocalDate.of(2026, 12, 31)
    val _    = Calendar.calendar(Property(Some(date))) {
      summon[Calendar].showMonth(YearMonth.from(date))
      summon[Calendar].focusedDateProperty.set(date)
    }
  }
}
