package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.property.Property
import com.anjunar.scalaee.ui.browser.{Engine, EventRule, Keys, PrimaryClick, Watch}
import com.anjunar.scalaee.ui.remote.testkit.Mirror
import org.scalatest.funsuite.AnyFunSuite

import scala.util.Random

/** The difference between what a browser has and what a tree is by now (16.3). */
class RemoteTreeSpec extends AnyFunSuite {

  private final class Pair {
    var wakes  = 0
    val tree   = new RemoteTree(() => wakes += 1, _())
    val mirror = new Mirror

    def element(tag: String, children: RemoteNode*): RemoteElement = {
      val made = new RemoteElement(tag, tree)
      children.foreach(made.insertBefore(_, None))
      made
    }
    def text(value: String): RemoteText = new RemoteText(value, tree)

    def show(): Unit = {
      val out = new JsonText
      tree.writeAll(out)
      mirror.begin(Engine.parseJson(out.toString))
      check()
    }

    /** Brings the browser up to date; the operations it took. */
    def update(): String = {
      val out = new JsonText
      tree.writeChanges(out)
      mirror.operations = 0
      mirror.follow(Engine.parseJson(s"[$out]"))
      check()
      out.toString
    }

    /** What the page has, as `Mirror.show` says what the browser has. */
    private def meantAs(node: RemoteNode): String = node match {
      case text: RemoteText       => s"'${text.getText}'"
      case element: RemoteElement =>
        Mirror.shown(
          element.tagName, element.attributePairs.toMap, element.stylePairs.toMap,
          element.shownProperties.toMap, Engine.parseJson(element.shownListeners.mkString("[", ",", "]")).toString, element.shownChildren.toVector.map(meantAs)
        )
    }

    private def check(): Unit = {
      val shown = mirror.root.children.toVector.map(Mirror.show)
      val meant = tree.root.shownChildren.toVector.map(meantAs)
      assert(shown == meant)
      assert(mirror.size == tree.size)
    }
  }

  private def rows(pair: Pair, names: String*): Seq[RemoteElement] =
    names.map(name => pair.element("li", pair.text(name)))

  test("a tree is written with its parts, the empty ones left out") {
    val pair = new Pair
    val link = pair.element("a", pair.text("on \"it\"\n"))
    link.setAttribute("href", "/x")
    link.on("click")(_ => ())
    val field = pair.element("input")
    field.setProperty("value", "ä\u2028")
    field.setStyle("color", "red")
    pair.tree.root.insertBefore(pair.element("p", link, field), None)

    val out = new JsonText
    pair.tree.writeAll(out)

    assert(out.toString == """[["p",0,[["a",{"href":"/x"},["on \"it\"\n"],0,0,["click"]],["input",0,0,{"color":"red"},{"value":"ä""" + "\u2028" + """"}]]]]""")
  }

  test("listeners are written with what the browser is to do about them") {
    val field = (new Pair).element("input")
    field.on("input")(_ => ())
    field.on("drop", EventRule.prevent)(_ => ())
    val enter = field.on("keydown", Keys("Enter", " ").plain.ignoreInside("a"))(_ => ())
    assert(field.shownListeners.mkString(",") == """"input",["drop",32],["keydown",1,["Enter"," "],"a"]""")
    val all = List.fill(2)(field.on("keydown")(_ => ()))
    assert(field.shownListeners.mkString(",") == """"input",["drop",32],["keydown",1,["Enter"," "],"a"],"keydown"""")
    enter.close()
    all.foreach(_.close())
    // How often, is the page's own business; that a form is sent to the page and only once at a time, is said for it.
    val click = field.on("click", PrimaryClick.ignoreInside("b"))(_ => ())
    field.on("submit")(_ => ())
    assert(field.shownListeners.mkString(",") == """"input",["drop",32],["click",2,[],"b"],["submit",2080]""")
    click.close()
  }

  test("what was said of a listener once is not said again") {
    val pair = new Pair
    def row  = {
      val made = pair.element("li")
      made.on("click", EventRule.any.ignoreInside("button"))(_ => ())
      made
    }
    pair.tree.root.insertBefore(row, None)
    pair.show()
    val another = row
    another.on("keydown")(_ => ())
    pair.tree.root.insertBefore(another, None)
    pair.tree.root.insertBefore(row, None)
    assert(pair.update() == """["+",1,0,[["li",0,0,0,0,[0,"keydown"]],["li",0,0,0,0,[0]]]]""")
  }

  test("a rule that changes is told again, and a listener that wants nothing is not told of") {
    val pair  = new Pair
    val box   = pair.element("div")
    val rule  = Property(EventRule.never)
    val keeps = box.on("keydown", rule)(_ => ())
    pair.tree.root.insertBefore(box, None)
    pair.show()
    assert(pair.mirror.find("div").head.listeners.isEmpty)
    rule.set(Keys("Escape"))
    assert(pair.update() == """["l",2,[["keydown",0,["Escape"]]]]""")
    val blurs = box.onWindow("blur", EventRule.any)(_ => ())
    assert(pair.update() == s"""["l",2,[0,["blur",${RemoteElement.AtWindow}]]]""")
    assert(pair.tree.atWindow.toSeq == Seq(box))
    keeps.close()
    blurs.close()
    assert(pair.update() == """["l",2,[]]""")
    assert(pair.tree.atWindow.isEmpty)
    rule.set(EventRule.any)
    assert(pair.update() == "")
  }

  test("a browser looks at elements while it has them and somebody wants to know") {
    val pair = new Pair
    val box  = pair.element("div")
    val rows = pair.element("ul")
    val list = pair.element("div", rows)
    val told = scala.collection.mutable.ArrayBuffer.empty[String]
    box.onSize(size => told += size.toString)
    pair.tree.root.insertBefore(box, None)
    pair.show()
    val out = new JsonText
    pair.tree.writeCommands(out, more = false)
    assert(out.toString == s"""["w",1,${Watch.Size},2]""")

    val viewport = list.watch(Watch.Viewport, List(rows), Nil)(found => told += found.mkString(" "))
    assert(pair.update() == "")
    pair.tree.root.insertBefore(list, None)
    assert(pair.update().endsWith(s""",["w",2,${Watch.Viewport},3,4]"""))
    pair.tree.report(1, Vector(1, 2, 3, 4))
    pair.tree.report(2, Vector(1, 2, 3, 4, -1))
    // What no watch asks for, and what is none of its answers.
    pair.tree.report(1, Vector(1, 2))
    pair.tree.report(7, Vector(1))
    assert(told.size == 2 && told(1).split(' ').length == 5)

    // It goes and comes back as another element of the browser's.
    pair.tree.root.removeChild(list)
    assert(pair.update() == """["-",3],["w",2]""")
    pair.tree.root.insertBefore(list, None)
    assert(pair.update().endsWith(s""",["w",2,${Watch.Viewport},5,6]"""))
    viewport.close()
    assert(pair.update() == """["w",2]""")

    var asked = 0
    box.ask(Watch.Visible, Nil)(_ => asked += 1)
    assert(pair.update() == s"""["w",3,${Watch.Visible},2]""")
    pair.tree.report(3, Vector(1))
    pair.tree.report(3, Vector(0))
    assert(asked == 1 && pair.update() == """["w",3]""")

    box.ask(Watch.NaturalWidth, List(2.0))(_ => ())
    assert(pair.update() == s"""["w",4,${Watch.NaturalWidth},2,[2]]""")
  }

  test("a browser is not told of a style that it has put there itself") {
    val pair   = new Pair
    val window = pair.element("div")
    pair.tree.root.insertBefore(window, None)
    pair.show()
    def told(): String = { val out = new JsonText; pair.tree.writeChanges(out); out.toString }
    window.setStyle("left", "10px")
    window.showsStyle("left", "20px")
    assert(told() == "" && window.style("left").contains("20px"))
    window.setStyle("left", "20px")
    assert(told() == "")
    // One that it may show in another way is said for certain.
    window.showsStyle("left", "")
    window.setStyle("left", "20px")
    assert(pair.update() == """["s",2,{"left":"20px"}]""")
  }

  test("of a long text that a field begins with the browser tells what is new, and only what it tells is limited") {
    val pair  = new Pair
    val field = pair.element("input")
    val other = pair.element("input")
    val text  = "long " * 1000
    field.setProperty("value", text)
    other.setProperty("value", "x" * 9000)
    pair.tree.root.insertBefore(field, None)
    pair.show()
    // One that comes later is no other.
    pair.tree.root.insertBefore(other, None)
    pair.update()
    assert(pair.tree.typed(2, new Edited(4, text.length - 5, "er ")) && pair.tree.toldAtLength == text.length + 2)
    assert(field.property[String]("value").contains("longer " + text.drop(5)))
    assert(pair.tree.typed(3, new Edited(8999, 0, "yz")) && pair.tree.toldAtLength == text.length + 2 + 9001)
    assert(other.property[String]("value").contains("x" * 8999 + "yz"))
  }

  test("half a surrogate pair is escaped, a whole one is not") {
    assert(new JsonText().string("\ud83d\ude00 \ud83d x \ude00").toString == "\"\ud83d\ude00 \\ud83d x \\ude00\"")
  }

  test("nothing is noted before a browser has the tree, and nothing where nothing changes") {
    val pair = new Pair
    val list = pair.element("ul", rows(pair, "a", "b")*)
    pair.tree.root.insertBefore(list, None)
    list.setAttribute("class", "x")
    assert(pair.wakes == 0)

    pair.show()
    list.setAttribute("class", "x")
    list.shownChildren.head.asInstanceOf[RemoteElement].shownChildren.head.asInstanceOf[RemoteText].setText("a")
    list.removeStyle("color")

    assert(pair.wakes == 0)
    assert(pair.update() == "")
  }

  test("a value that changes several times is written once, as it is at the end") {
    val pair = new Pair
    val text = pair.text("0")
    val item = pair.element("li", text)
    pair.tree.root.insertBefore(item, None)
    pair.show()

    (1 to 9).foreach { i =>
      text.setText(i.toString)
      item.setAttribute("class", s"c$i")
      item.setStyle("width", s"${i}px")
    }
    item.setAttribute("id", "gone")
    item.removeAttribute("id")

    assert(pair.update() == """["t",3,"9"],["a",2,{"class":"c9","id":null}],["s",2,{"width":"9px"}]""")
  }

  test("a row that is added, moved or removed is one operation") {
    val pair = new Pair
    val all  = rows(pair, (0 until 100).map(_.toString)*)
    val list = pair.element("ul", all*)
    pair.tree.root.insertBefore(list, None)
    pair.show()

    list.insertBefore(pair.element("li", pair.text("new")), Some(all(50)))
    pair.update()
    assert(pair.mirror.operations == 1)

    list.insertBefore(all(99), Some(all(0)))
    assert(pair.update() == s"""["+",${list.number},${all(0).number},[${all(99).number}]]""")

    list.removeChild(all(7))
    pair.update()
    assert(pair.mirror.operations == 1)
  }

  test("rows that come together are one operation, in their order") {
    val pair = new Pair
    val list = pair.element("ul", rows(pair, "a", "e")*)
    pair.tree.root.insertBefore(list, None)
    pair.show()
    val last = list.shownChildren.last

    rows(pair, "b", "c", "d").foreach(list.insertBefore(_, Some(last)))

    assert(pair.update() == """["+",2,5,[["li",0,["b"]],["li",0,["c"]],["li",0,["d"]]]]""")
  }

  test("what comes and goes between two messages is not in them") {
    val pair = new Pair
    val list = pair.element("ul")
    pair.tree.root.insertBefore(list, None)
    pair.show()

    val row = pair.element("li", pair.text("short"))
    list.insertBefore(row, None)
    row.setAttribute("class", "x")
    list.removeChild(row)

    assert(pair.update() == "")
  }

  test("a node that moves out of one that goes stays the browser's node") {
    val pair  = new Pair
    val field = pair.element("input")
    val old   = pair.element("div", pair.element("p", field))
    pair.tree.root.insertBefore(old, None)
    pair.show()
    val number = field.number

    pair.tree.root.insertBefore(pair.element("form", pair.element("label", field)), None)
    pair.tree.root.removeChild(old)
    pair.update()

    assert(field.number == number)
    assert(old.number == 0)
  }

  test("a node that was gone is new when it comes back, and its changes are noted again") {
    val pair = new Pair
    val text = pair.text("a")
    val part = pair.element("p", text)
    pair.tree.root.insertBefore(part, None)
    pair.show()

    pair.tree.root.removeChild(part)
    pair.update()
    text.setText("b")
    pair.tree.root.insertBefore(part, None)
    pair.update()
    text.setText("c")

    assert(pair.update().endsWith(""","c"]"""))
  }

  test("clearing and filling an element again leaves the browser with what is there") {
    val pair = new Pair
    val all  = rows(pair, "a", "b", "c")
    val list = pair.element("ul", all*)
    pair.tree.root.insertBefore(list, None)
    pair.show()

    list.clearChildren()
    list.insertBefore(all(2), None)
    list.insertBefore(all(0), None)
    pair.update()

    assert(pair.mirror.text == "ca")
  }

  test("commands follow the changes, and a focus on nothing is none") {
    val pair  = new Pair
    val field = pair.element("input")
    pair.tree.scrollTo(None)
    pair.show()
    val out = new JsonText
    pair.tree.writeCommands(out, more = false)
    assert(out.toString == """["y",""]""")

    pair.element("input").focus()
    field.focus()
    pair.tree.pushUrl("/a?b=\"")
    pair.tree.root.insertBefore(field, None)

    assert(pair.update() == """["+",1,0,[["input"]]],["f",2],["u","/a?b=\""]""")
  }

  test("a longest rise") {
    def rise(places: Int*): Seq[Int] = places.zip(RemoteTree.longestRise(places.toArray)).collect { case (place, true) => place }
    assert(rise() == Nil)
    assert(rise(0, 0) == Nil)
    assert(rise(1, 2, 3) == Seq(1, 2, 3))
    assert(rise(5, 1, 0, 2, 3, 4) == Seq(1, 2, 3, 4))
    assert(rise(3, 1, 2, 0, 5, 4) == Seq(1, 2, 4))
  }

  test("whatever happens to a tree, the browser follows") {
    (1 to 300).foreach { seed =>
      val random = new Random(seed)
      val pair   = new Pair
      var spare  = Vector.empty[RemoteNode]
      var count  = 0

      def fresh(depth: Int): RemoteNode = {
        count += 1
        if (random.nextInt(3) == 0) pair.text(s"t$count")
        else pair.element(s"e${random.nextInt(4)}", (0 until (if (depth == 0) 0 else random.nextInt(4))).map(_ => fresh(depth - 1))*)
      }
      def everything(of: RemoteElement): Vector[RemoteNode] = of.shownChildren.toVector.flatMap {
        case element: RemoteElement => element +: everything(element)
        case node                   => Vector(node)
      }
      def isBelow(node: RemoteNode, above: RemoteNode): Boolean =
        (node eq above) || (node.parentElement match {
          case Some(parent: RemoteElement) => isBelow(parent, above)
          case _                           => false
        })

      (0 until 3).foreach(_ => pair.tree.root.insertBefore(fresh(3), None))
      pair.show()

      (1 to 12).foreach { _ =>
        (0 to random.nextInt(8)).foreach { _ =>
          val nodes    = everything(pair.tree.root)
          val elements = pair.tree.root +: nodes.collect { case element: RemoteElement => element }
          val parent   = elements(random.nextInt(elements.size))
          def anchor   = {
            val children = parent.shownChildren
            if (children.isEmpty || random.nextInt(4) == 0) None else Some(children(random.nextInt(children.length)))
          }
          random.nextInt(9) match {
            case 0 | 1 => parent.insertBefore(fresh(2), anchor)
            case 2 if nodes.nonEmpty =>
              val gone = nodes(random.nextInt(nodes.size))
              gone.parentElement.get.removeChild(gone)
              spare :+= gone
            case 3 if spare.nonEmpty =>
              val back = spare(random.nextInt(spare.size))
              spare = spare.filterNot(_ eq back)
              if (back.parentElement.isEmpty) parent.insertBefore(back, anchor)
            case 4 | 5 if nodes.nonEmpty =>
              val moved = nodes(random.nextInt(nodes.size))
              // A component never moves into one of its own, nor two of them into each other between two messages.
              if (!isBelow(parent, moved) && moved.number == 0 || (moved.parentElement.contains(parent)))
                if (!anchor.contains(moved)) parent.insertBefore(moved, parent.shownChildren.find(node => !(node eq moved)))
            case 6 =>
              nodes.collect { case text: RemoteText => text }.headOption.foreach(_.setText(s"c${random.nextInt(100)}"))
            case 7 => parent.setAttribute(s"a${random.nextInt(3)}", random.nextInt(9).toString)
            case 8 =>
              if (random.nextBoolean()) parent.removeAttribute(s"a${random.nextInt(3)}")
              else parent.setProperty("value", random.nextInt(9).toString)
            case _ => ()
          }
        }
        withClue(s"seed $seed: ")(pair.update())
      }
    }
  }
}
