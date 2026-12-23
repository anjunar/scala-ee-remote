package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.ListProperty
import com.anjunar.scalaee.ui.browser.Watch
import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent, UiEnvironment}
import com.anjunar.scalaee.ui.control.data.ListDataSource
import com.anjunar.scalaee.ui.control.datagrid.DataGrid
import com.anjunar.scalaee.ui.control.table.{TableColumn, TableView}
import com.anjunar.scalaee.ui.control.virtuallist.VirtualListView
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.Button.button
import com.anjunar.scalaee.ui.html.EventDsl.onClick
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.remote.testkit.Mirror
import org.scalatest.funsuite.AsyncFunSuite

import scala.concurrent.{ExecutionContext, Future}

/** The virtual lists in a page that lives on a server (16.8): they show what fits into the size that the browser tells, and
  * where it says that the user is. The browser here is the protocol alone; `lists.spec.mjs` has a real one.
  */
class RemoteListsSpec extends AsyncFunSuite {
  import RemoteListsSpec.*
  import TestBrowser.until

  override implicit def executionContext: ExecutionContext = ExecutionContext.global

  private def entries(count: Int): ListProperty[Entry] = ListProperty((0 until count).map(new Entry(_))*)

  private def table(all: ListProperty[Entry], keep: TableView[Entry] => Unit = _ => ())(using AbstractComponent): Unit = {
    import TableColumn.{prefWidth as _, *}
    import TableView.*
    keep(tableView(all) {
      column[Entry, Int]("Number") { TableColumn.prefWidth = 100; cell { (entry: Entry) => text(entry.number.toString) {} } }
      column[Entry, String]("Action") { TableColumn.prefWidth = 100; cell { (_: Entry) => button("go")(onClick(_ => ())) } }
    })
  }

  private def list(all: ListProperty[Entry], keep: VirtualListView[Entry] => Unit = _ => ())(
      settings: VirtualListView[Entry] ?=> Unit = ()
  )(using AbstractComponent): Unit = {
    import VirtualListView.*
    keep(virtualList(ListDataSource.of(all)) {
      estimateHeight = 40
      settings
      cellRenderer = (entry: Entry | Null, index: Int) => text(if (entry == null) s"… $index" else entry.number.toString) {}
    })
  }

  /** A browser of the page `body`, once it is asked for sizes. */
  private def open(cookies: String = "")(body: AbstractComponent ?=> Unit)(using at: UiEnvironment => Unit = _ => ()): Future[TestBrowser] = {
    val ui = new RemoteUi(visit => { at(visit.environment); new Block(body) })
    val browser = new TestBrowser(ui, cookies = cookies)
    // The page may ask for sizes a moment later only.
    until { browser.read(); browser.mirror.watches.nonEmpty }.map(_ => browser)
  }

  extension (browser: TestBrowser) {
    private def the(name: String): Vector[Mirror.Element] =
      browser.mirror.root.descendants.filter(_.attribute("class").split(' ').contains(name))

    /** The browser measures the elements named `name`, and shows what comes of it. */
    private def size(name: String, width: Double, height: Double): Unit = sizes(the(name).map(_ -> (width, height)))
    private def sizes(all: Vector[(Mirror.Element, (Double, Double))]): Unit = {
      val told = all.flatMap { case (element, (width, height)) =>
        browser.mirror.watches.collect {
          case (number, (Watch.Size, Vector(`element`)))        => s"[$number,$width,$height,$width,$height]"
          case (number, (Watch.Viewport, Vector(`element`, _))) => s"[$number,$width,$height,$width,$height,-1]"
        }
      }
      browser.say(s""""type":"#","news":[${told.mkString(",")}]""")
      browser.read()
    }
    private def scroll(name: String, top: Double, left: Double = 0): Unit = {
      browser.event(the(name).head, "scroll", s""","alone":1,"top":$top,"left":$left""")
      browser.read()
    }
    private def rows: Vector[Int]  = the("ui-table-row-slot").map(_.children.head.asInstanceOf[Mirror.Element].children.head).map {
      case slot: Mirror.Element => slot.textContent.toInt
      case _                    => -1
    }.sorted
    private def cells: Vector[Int] = the("ui-virtual-list-cell").map(_.textContent.toInt).sorted
    private def scrolls: Vector[Vector[Any]] = browser.mirror.commands.filter(_.head == "m").toVector
  }

  private def isRun(numbers: Vector[Int]): Boolean = numbers == (numbers.head to numbers.last)

  test("a table shows the rows that fit, and as many again on either side") {
    open()(table(entries(100_000))).map { browser =>
      browser.size("ui-table-viewport", 600, 320)
      assert(browser.rows.head == 0 && browser.rows.last >= 19 && browser.rows.size < 40 && isRun(browser.rows))
      browser.scroll("ui-table-viewport", 1_600_000)
      assert(browser.rows.contains(49_990) && browser.rows.contains(50_019) && browser.rows.size < 60 && isRun(browser.rows))
      assert(browser.scrolls.isEmpty)
      // The same again changes nothing, and nothing is sent for it.
      val before = browser.texts.size
      browser.scroll("ui-table-viewport", 1_600_000)
      browser.size("ui-table-viewport", 600, 320)
      assert(browser.texts.drop(before).forall(!_.contains("\"do\"")))
    }
  }

  test("a grid has as many columns as fit") {
    import DataGrid.*
    open()(dataGrid(ListDataSource.of(entries(1000))) {
      itemWidthPx = 100
      itemHeightPx = 100
      gapPx = 0
      cellRenderer = (entry: Entry | Null, _: Int) => text(if (entry == null) "" else entry.number.toString) {}
    }).flatMap { browser =>
      def columns: Int = { browser.read(); browser.the("ui-data-grid-cell").map(_.styles("left")).distinct.size }
      browser.size("ui-data-grid-viewport", 420, 300)
      for {
        _ <- until(columns == 4)
        _ = browser.size("ui-data-grid-viewport", 220, 300)
        _ <- until(columns == 2)
      } yield assert(browser.the("ui-data-grid-cell").size < 40)
    }
  }

  test("rows that are higher than expected make the list longer, and the browser keeps what is seen in its place") {
    open()(list(entries(1000))()).map { browser =>
      browser.size("ui-virtual-list-viewport", 600, 400)
      browser.scroll("ui-virtual-list-viewport", 4000)
      assert(browser.cells.contains(100) && isRun(browser.cells))
      val above  = browser.the("ui-virtual-list-cell").filter(_.textContent.toInt < 100)
      val before = browser.cells
      assert(above.nonEmpty)
      browser.sizes(above.map(_ -> (600.0, 50.0)))
      // It has moved what is seen by itself, or keeps it there (`lists.spec.mjs`), and is not told to scroll.
      assert(browser.scrolls.isEmpty && browser.cells.contains(100) && isRun(browser.cells))
      browser.scroll("ui-virtual-list-viewport", 4000 + above.size * 10)
      assert(browser.cells.contains(100) && browser.cells.last == before.last && isRun(browser.cells))
    }
  }

  test("a list goes to an item at once, and hears no echo of it") {
    var shown: VirtualListView[Entry] | Null = null
    var at: UiEnvironment | Null             = null
    given (UiEnvironment => Unit)            = environment => at = environment
    open()(list(entries(1000), shown = _)()).flatMap { browser =>
      browser.size("ui-virtual-list-viewport", 600, 400)
      at.nn.dispatcher.turn(shown.nn.scrollTo(500))
      until { browser.read(); browser.scrolls.nonEmpty }.map { _ =>
        assert(browser.scrolls.map(_.drop(2)) == Vector(Vector(20_000, null)))
        assert(browser.cells.contains(500) && browser.cells.contains(509))
      }
    }
  }

  test("a list that is kept tells the browser where it was, and is there again") {
    def kept: AbstractComponent ?=> Unit = list(entries(1000)) {
      VirtualListView.crawlable = true
      VirtualListView.crawlId = "kept"
    }
    open()(kept).flatMap { first =>
      first.size("ui-virtual-list-viewport", 600, 400)
      first.scroll("ui-virtual-list-viewport", 8000)
      until { first.read(); first.mirror.commands.exists(_.head == "c") }.flatMap { _ =>
        val cookie = first.mirror.commands.filter(_.head == "c").last(1).toString
        assert(cookie.startsWith("ui-crawl-"))
        open(cookies = cookie.takeWhile(_ != ';'))(kept).flatMap { again =>
          again.size("ui-virtual-list-viewport", 600, 400)
          until { again.read(); again.scrolls.nonEmpty }.map { _ =>
            assert(again.scrolls.head(2) == 8000)
            assert(again.cells.contains(200))
          }
        }
      }
    }
  }

  test("a table takes its keys where it has the focus itself, and leaves those of a control in it") {
    var shown: TableView[Entry] | Null = null
    open()(table(entries(100), shown = _)).map { browser =>
      browser.size("ui-table-viewport", 600, 320)
      val view = browser.the("ui-table-view").head
      assert(view.rules("keydown").exists(rule => rule(1).asInstanceOf[Vector[Any]].contains("ArrowDown")))
      browser.event(view, "keydown", ""","key":"ArrowDown"""")
      browser.event(view, "keydown", ""","key":"ArrowDown"""")
      assert(shown.nn.selectedIndexProperty.get == 1)
      browser.event(browser.mirror.find("button").head, "keydown", ""","key":"ArrowDown"""")
      assert(shown.nn.selectedIndexProperty.get == 1)
    }
  }

  test("a click chooses a row, but not the focus that it brings, and not a click on a button in the row") {
    var shown: TableView[Entry] | Null = null
    open()(table(entries(1000), shown = _)).map { browser =>
      browser.size("ui-table-viewport", 600, 320)
      browser.scroll("ui-table-viewport", 3200)
      browser.event(browser.the("ui-table-view").head, "focusin")
      assert(browser.scrolls.isEmpty && shown.nn.selectedIndexProperty.get == -1)
      val row = browser.the("ui-table-row").find(_.textContent.startsWith("103")).get
      browser.click(row.descendants.filter(_.attribute("class").contains("ui-table-cell")).head)
      browser.read()
      assert(shown.nn.selectedIndexProperty.get == 103 && row.attribute("aria-selected") == "true")
      // That the click was on a button in the row, the browser knows.
      val other = browser.the("ui-table-row").find(_.textContent.startsWith("105")).get
      val not   = (other +: other.descendants).flatMap(element => element.rules("click").filter(_.size == 3).map(rule => s"""[${browser.mirror.numberOf(element)},"${rule(2)}"]"""))
      browser.click(other.descendants.find(_.tag == "button").get, s""","not":[${not.mkString(",")}]""")
      assert(shown.nn.selectedIndexProperty.get == 103)
    }
  }

  test("a browser that tells nonsense gets no more rows than a wall of screens shows") {
    open()(table(entries(100_000))).map { browser =>
      browser.size("ui-table-viewport", 1e12, 1e12)
      assert(browser.rows.size < 1000)
      browser.scroll("ui-table-viewport", 1e300, -5)
      assert(browser.rows.size < 1000)
      browser.size("ui-table-viewport", -1, -1)
      browser.say(""""type":"#","news":[[1,"a",null,{}],[99999,1,1,1],5,[]]""")
      browser.scroll("ui-table-viewport", 0)
      assert(browser.rows.head == 0 && browser.session.isOpen)
    }
  }

  test("a scroll by one screen sends the rows that are new, and no others") {
    open()(table(entries(100_000))).map { browser =>
      browser.size("ui-table-viewport", 600, 320)
      browser.scroll("ui-table-viewport", 32_000)
      val known = browser.the("ui-table-row-slot")
      browser.scroll("ui-table-viewport", 32_320)
      val now = browser.the("ui-table-row-slot")
      assert(now.count(row => known.exists(_ eq row)) >= known.size / 2)
      assert(browser.texts.last.length < 12_000)
    }
  }
}

private object RemoteListsSpec {
  final class Entry(val number: Int)

  final class Block(body: AbstractComponent ?=> Unit) extends AbstractCustomComponent {
    override def compose(): Unit = DslLayer.render(this)(body(using this))
  }
}
