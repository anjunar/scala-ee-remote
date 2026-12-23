package com.anjunar.scalaee.ui.browsertests

import com.anjunar.scalaee.property.{ListProperty, Property}
import com.anjunar.scalaee.ui.browser.{DomRoot, UiBrowser}
import com.anjunar.scalaee.ui.component.{AbstractComponent, Runtime}
import com.anjunar.scalaee.ui.control.data.{ListDataSource, RemoteListProperty, RemoteLoader, RemotePage, RemoteSort}
import com.anjunar.scalaee.ui.control.datagrid.DataGrid
import com.anjunar.scalaee.ui.control.table.{ColumnResizePolicy, TableColumn, TableDirection, TableSelectionMode, TableView}
import com.anjunar.scalaee.ui.control.table.forms.TableComboBoxCell.comboBoxCell
import com.anjunar.scalaee.ui.control.virtuallist.VirtualListView
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.AttributeDsl.{id, id_=}
import com.anjunar.scalaee.ui.html.Button.{button, buttonType}
import com.anjunar.scalaee.ui.html.Div
import com.anjunar.scalaee.ui.html.Div.div
import com.anjunar.scalaee.ui.html.EventDsl.onClick
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.html.{AttributeDsl, ElementComponent}
import com.anjunar.scalaee.ui.viewport.Viewport
import com.anjunar.scalaee.ui.viewport.Viewport.{WindowConf, WindowPlacement, viewport}
import org.scalajs.dom

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.annotation.{JSExport, JSExportTopLevel}

// The virtual lists in a browser, twice (`listFixtures`, test/lists.spec.mjs): in the page itself, and on a server whose
// page the browser shows (16). What a test sees of the two has to be the same.

final class ListEntry(val number: Int) {
  val name: Property[String]  = Property(s"Entry $number")
  val done: Property[Boolean] = Property(number % 3 == 0)
  val size: Property[String]  = Property("small")
}

final case class EntryQuery(from: Int, count: Int, sorting: Seq[RemoteSort])

/** One of the lists in a frame of 600 by 400 pixels. */
final class ListPage(kind: String, loadTime: () => Double, loads: mutable.ArrayBuffer[String])(using ExecutionContext) extends ElementComponent {
  val tagName = "main"

  val entries: ListProperty[ListEntry]             = ListProperty((0 until (if (kind == "grid") 10000 else 100000)).map(new ListEntry(_))*)
  val variable: Property[Boolean]                  = Property(kind == "tall")
  var list: Option[VirtualListView[ListEntry]]     = None
  var grid: Option[DataGrid[ListEntry]]            = None
  var table: Option[TableView[ListEntry]]          = None
  var place: Option[Viewport]                      = None
  val log: mutable.ArrayBuffer[String]             = mutable.ArrayBuffer.empty

  // What a REST resource or a query on a database would do.
  private def query(query: EntryQuery): Future[RemotePage[ListEntry, EntryQuery]] = {
    loads += s"${query.from}+${query.count}${query.sorting.map(sort => s" ${sort.field} ${sort.direction}").mkString}"
    val answer = Promise[RemotePage[ListEntry, EntryQuery]]()
    val _      = js.timers.setTimeout(loadTime()) {
      val total   = 5000
      val falling = query.sorting.exists(!_.ascending)
      val numbers = (query.from until math.min(total, query.from + query.count)).map(at => if (falling) total - 1 - at else at)
      answer.success(RemotePage(numbers.map(new ListEntry(_)), offset = Some(query.from), totalCount = Some(total)))
    }
    answer.future
  }

  private def loaded: ListDataSource[ListEntry] = new RemoteListProperty[ListEntry, EntryQuery](
    RemoteLoader(query), EntryQuery(0, 80, Nil), executionContext = summon[ExecutionContext],
    sortUpdater = Some((query, sorting) => query.copy(sorting = sorting)),
    rangeQueryUpdater = Some((query, from, count) => query.copy(from = from, count = count))
  )

  /** Heights that no estimate knows: 30, 42, 54, 66 or 78 pixels. */
  private def height(number: Int): String = s"height: ${30 + number % 5 * 12}px; box-sizing: border-box"

  private def entry(entry: ListEntry | Null, index: Int)(using AbstractComponent): Unit = {
    val _ = div {
      AttributeDsl.setAttribute("class", "entry")
      AttributeDsl.setAttribute("style", if (entry == null) "height: 40px" else height(entry.number))
      if (entry == null) text(s"… $index") {} else text(entry.name) {}
    }
  }

  private def listOf(source: ListDataSource[ListEntry])(using AbstractComponent): Unit = {
    import VirtualListView.*
    list = Some(virtualList(source) {
      estimateHeight = 40
      if (kind.startsWith("kept")) { crawlable = true; crawlId = kind }
      if (kind == "paged") { paging = true; pageSize = 8 }
      if (kind == "headed") header { div { AttributeDsl.setAttribute("style", "height: 100px"); text("Header") {} } }
      cellRenderer = (item: ListEntry | Null, index: Int) => entry(item, index)
    })
  }

  private def gridOf(source: ListDataSource[ListEntry])(using AbstractComponent): Unit = {
    import DataGrid.*
    grid = Some(dataGrid(source) {
      itemWidthPx = 180
      itemHeightPx = 100
      gapPx = 10
      cellRenderer = (item: ListEntry | Null, index: Int) => text(if (item == null) s"… $index" else item.name.get) {}
    })
  }

  private def tableOf(source: ListDataSource[ListEntry])(using AbstractComponent): Unit = {
    import TableColumn.{prefWidth as _, *}
    import TableView.*
    table = Some(tableView(source) {
      variableRowHeight = variable
      if (kind == "edited" || kind == "menu") editable = true
      if (kind == "menu") tableMenuButtonVisible = true
      if (kind == "shared-table") columnResizePolicy = ColumnResizePolicy.NextColumn
      if (kind == "rtl-table") direction = TableDirection.RightToLeft
      summon[TableView[ListEntry]].selectionModel.selectionMode = TableSelectionMode.Multiple
      onRowDoubleClick[ListEntry](entry => log += s"opened ${entry.number}")
      column[ListEntry, Int]("Number") {
        TableColumn.prefWidth = 100
        TableColumn.sortable = true
        TableColumn.sortKey = "number"
        cell { (item: ListEntry) => div { if (kind == "tall") AttributeDsl.setAttribute("style", height(item.number)); text(item.number.toString) {} } }
      }
      column[ListEntry, String]("Name") {
        TableColumn.prefWidth = 200
        cellValueFactory = _.value.name
        if (kind == "edited") textFieldCell()
      }
      def state(): Unit = {
        column[ListEntry, Boolean]("Done") {
          TableColumn.prefWidth = 150
          cellValueFactory = _.value.done
          if (kind == "edited") checkBoxCell
        }
        column[ListEntry, String]("Size") {
          TableColumn.prefWidth = 150
          cellValueFactory = _.value.size
          if (kind == "edited") choiceBoxCell(ListProperty("small", "medium", "large"))
          if (kind == "menu") comboBoxCell(ListProperty("small", "medium", "large"))
        }
      }
      if (kind == "grouped-table") columnGroup[ListEntry]("State")(state()) else state()
      column[ListEntry, String]("Actions") {
        TableColumn.prefWidth = 300
        cell { (item: ListEntry) => button("Log") { buttonType("button"); onClick(_ => log += s"pressed ${item.number}") } }
      }
    })
  }

  override def compose(): Unit = DslLayer.render(this) {
    val _ = div {
      id = "frame"
      AttributeDsl.setAttribute("style", "width: 600px; height: 400px; display: flex")
      kind match {
        case "list" | "kept" | "paged" | "headed" => listOf(ListDataSource.of(entries))
        case "loaded-list" | "kept-loaded"        => listOf(loaded)
        case "grid"                               => gridOf(ListDataSource.of(entries))
        case "table" | "tall" | "edited" | "shared-table" | "grouped-table" | "rtl-table" => tableOf(ListDataSource.of(entries))
        case "loaded-table"                       => tableOf(loaded)
        case "windows"                            => place = Some(viewport { AttributeDsl.setAttribute("style", "position: relative; width: 600px; height: 400px") })
        case "menu"                               => viewport {
            div { AttributeDsl.setAttribute("style", "width: 600px; height: 400px; display: flex"); tableOf(ListDataSource.of(entries)) }
          }
      }
    }
    val _ = button("Elsewhere") { id = "elsewhere"; buttonType("button") }
  }
}

@JSExportTopLevel("listFixtures")
object ListFixtures {
  private val made     = mutable.ArrayBuffer.empty[ListPage]
  private var bench: Option[RemoteBench] = None
  private val loads    = mutable.ArrayBuffer.empty[String]
  private var loadTime = 0.0

  private def page: ListPage = made.last

  private def newPage(kind: String)(using ExecutionContext): ListPage = {
    made += new ListPage(kind, () => loadTime, loads)
    page
  }

  /** Mounts the list `kind` in the page. */
  @JSExport
  def local(container: dom.Element, kind: String): Unit = {
    given ExecutionContext = ExecutionContext.global
    val _ = Runtime.mountRoot(newPage(kind), new DomRoot(container), UiBrowser.environment())
  }

  /** Shows the list `kind` of a server that is `delay` milliseconds away. */
  @JSExport
  def remote(container: dom.Element, kind: String, delay: Double): Unit = {
    bench = Some(new RemoteBench(visit => newPage(kind)(using visit.environment.executionContext)))
    bench.foreach(_.start(container, delay))
  }

  /** How many pages the server has made so far. */
  @JSExport def pages(): Int                       = made.size
  @JSExport def delay(value: Double): Unit      = bench.foreach(_.latency = value)
  @JSExport def cut(reachable: Boolean): Unit   = bench.foreach(_.cut(reachable))
  @JSExport def reach(): Unit                   = bench.foreach(_.reach())
  @JSExport def restart(): Unit                 = bench.foreach(_.restart())
  @JSExport def told(from: Int): js.Array[String]  = bench.fold(js.Array[String]())(_.told.jsSlice(from))
  @JSExport def heard(from: Int): js.Array[String] = bench.fold(js.Array[String]())(_.heard.jsSlice(from))

  /** How long a loader takes, and what the loaders were asked for. */
  @JSExport def loadsTake(milliseconds: Double): Unit = loadTime = milliseconds
  @JSExport def loaded(): js.Array[String]            = loads.toJSArray

  @JSExport
  def scrollTo(index: Int): Unit = {
    page.list.foreach(_.scrollTo(index))
    page.grid.foreach(_.scrollTo(index))
    page.table.foreach(_.scrollTo(index))
  }
  @JSExport def scrollToColumn(index: Int): Unit = page.table.foreach(_.scrollToColumnIndex(index))

  /** A change of the entries themselves, as when somebody else adds one. */
  @JSExport def insert(at: Int, name: String): Unit = {
    val added = new ListEntry(1)
    added.name.set(name)
    page.entries.insert(at, added)
  }
  @JSExport def rename(at: Int, name: String): Unit = page.entries(at).name.set(name)
  @JSExport def shorten(to: Int): Unit              = page.entries.setAll(page.entries.snapshot.take(to))
  @JSExport def entry(at: Int): String = {
    val found = page.entries(at)
    s"${found.name.get}|${found.done.get}|${found.size.get}"
  }

  @JSExport def selected(): js.Array[Int]   = page.table.fold(Vector.empty[Int])(_.selectedIndicesProperty.get).toJSArray
  @JSExport def focused(): Int              = page.table.fold(-1)(_.focusedIndexProperty.get)
  @JSExport def moveColumn(from: Int, to: Int): Boolean = page.table.exists(table => table.moveColumn(table.getVisibleLeafColumn(from).nn, to))
  @JSExport def log(): js.Array[String]     = page.log.toJSArray

  /** What the page itself knows of its columns, and of the window that was opened last. */
  @JSExport def columns(): js.Array[String] =
    page.table.fold(Vector.empty[String])(_.visibleLeafColumns.get.map(column => s"${column.textProperty.get} ${column.width}")).toJSArray

  private var conf: WindowConf = null

  @JSExport def openWindow(isCentered: Boolean, growsAlone: Boolean): Unit = page.place.foreach { viewport =>
    val placement = if (isCentered) WindowPlacement.Centered else WindowPlacement.Cascaded
    lines.set(1)
    conf = WindowConf("Offer", widthPx = 400, heightPx = 200, placement = placement, autoHeight = growsAlone, mobileSheet = false) {
      div { AttributeDsl.setAttribute("class", "lines"); summon[AbstractComponent].own(lines.observe(count => summon[Div].setStyle("height", s"${count * 20}px"))) }
    }
    page.environment.dispatch(Viewport.addWindow(conf)(using viewport))
  }
  private val lines = Property(1)
  @JSExport def fillWindow(count: Int): Unit   = lines.set(count)
  @JSExport def moveWindow(left: Double): Unit = conf.leftPx.set(left)
  @JSExport def window(): js.Array[Double]     = js.Array(conf.leftPx.get, conf.topPx.get, conf.widthProperty.get, conf.heightProperty.get)

  /** Where the list itself is, of which a server knows only what its browser has told. */
  @JSExport def scrollTop(): Double =
    page.list.map(_.scrollTopProperty.get).orElse(page.grid.map(_.scrollTopProperty.get)).orElse(page.table.map(_.scrollTopProperty.get)).getOrElse(0)
}
