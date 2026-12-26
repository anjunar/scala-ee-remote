package com.anjunar.scalaee.ui.remote.testkit

import com.anjunar.scalaee.ui.browser.{Engine, EventRule, PageHistory}
import com.anjunar.scalaee.ui.remote.{JsonText, RemoteUi, RemoteElement}

import java.util.concurrent.{LinkedBlockingQueue, TimeUnit}
import scala.collection.mutable
import scala.concurrent.duration.{DurationInt, FiniteDuration}

/** A page that is open in a browser of a test's, which looks at what it shows and does what its user does:
  *
  * {{{
  * page.field("Name").enter("Ada")
  * page.button("Save").click()
  * page.await(page.text.contains("Saved"))
  * }}}
  *
  * It speaks with the page as the browser's program does (docs/ARCHITECTURE.md 16.3), and does what the listeners' rules say. When
  * a call returns that does something, its handlers have run and what they changed is there. What comes after them, from `RemoteUi.later`, a
  * timer or a service, is what [[await]] is for; [[one]], [[button]], [[link]] and [[field]] wait by themselves until there is one.
  *
  * One thread uses a page.
  */
final class TestPage private[testkit] (server: TestPage.Server, opened: String) {
  import Mirror.Element
  import TestPage.*

  private val mirror                 = new Mirror
  private var come                   = new LinkedBlockingQueue[String | Int]
  private var wire: Wire | Null      = null
  private var isAway                 = false
  private var over                   = false
  private var parked                 = false
  private var entries                = Vector(opened)
  private var entry                  = 0
  private var focused: Element | Null = null
  private var valueBefore: Any       = null
  private val files                  = mutable.ArrayBuffer.empty[TestFile]

  // The protocol: the page's token, the last message, the last event and the last one that is done, and those that are not.
  private var token  = ""
  private var got    = 0
  private var said   = 0
  private var done   = 0
  private val undone = mutable.ArrayDeque.empty[(Int, String)]
  private var state  = ""

  // What the user has entered: what the page has not heard yet, and everything, for the page that is made again.
  private val typed = mutable.LinkedHashSet.empty[Element]
  private val edits = mutable.LinkedHashMap.empty[Element, Any]

  /** How long the page may take. */
  var patience: FiniteDuration = 10.seconds

  connect()
  waitFor("The page has not come")(token.nonEmpty || over)

  // ------------------------------------------------------------------------------------------------- what it shows

  /** What a user reads of the page: its lines, without what is hidden. */
  def text: String = { look(); textOf(mirror.root) }

  def title: String = all("title").headOption.fold("")(_.node.textContent)

  /** The address in the browser's address line. */
  def address: String = { look(); entries(entry) }

  /** The elements that match a selector of a style sheet, in the document's order, now. */
  def all(selector: String): Seq[TestElement] = found(Selector.matches(selector, _))

  /** The one element that matches, as soon as there is one. */
  def one(selector: String): TestElement = theOne(s"'$selector'")(Selector.matches(selector, _))

  /** The button that reads like this. */
  def button(name: String): TestElement =
    theOne(s"button '$name'")(element => Selector.matches("button, [role=button], input[type=submit], input[type=button]", element) && isNamed(element, name))

  def link(name: String): TestElement = theOne(s"link '$name'")(element => element.tag == "a" && element.attributes.contains("href") && isNamed(element, name))

  /** The control with this label, placeholder or name. */
  def field(label: String): TestElement = theOne(s"field '$label'") { element =>
    isControl(element) && (isNamed(element, label) || element.attribute("placeholder") == label || element.attribute("name") == label ||
      labelsOf(element).exists(textOf(_) == label))
  }

  /** The files that the page has given to its user since the last call, as the browser has saved them. */
  def takeFiles(): Seq[TestFile] = {
    look()
    val taken = files.toVector
    files.clear()
    taken
  }

  /** Whether the page has ended for good: the user is signed out, or somebody else has signed in. A browser loads the document
    * again then, and shows what the application answers by now.
    */
  def isOver: Boolean = { look(); over }

  /** Waits until this is so, and fails when it is not in time. */
  def await(isSo: => Boolean): Unit = waitFor("It has not come true")(isSo)

  // ---------------------------------------------------------------------------------------------- what its browser does

  /** Goes back to the address before. */
  def back(): Unit = act { if (entry == 0) throw new AssertionError("There is no address to go back to.") else go(entry - 1) }

  def forward(): Unit = act { if (entry == entries.size - 1) throw new AssertionError("There is no address to go forward to.") else go(entry + 1) }

  private def go(to: Int): Unit = {
    entry = to
    tell(_.raw(",\"url\":").string(entries(to)))
  }

  /** The connection breaks. The page goes on, and what the user does waits until [[comeBack]]. */
  def lose(): Unit = {
    isAway = true
    disconnect()
  }

  def comeBack(): Unit = {
    isAway = false
    look()
    waitFor("The page has not come back")(undone.isEmpty || over)
  }

  /** The browser comes to a server that does not know the page, as after a restart: another one is made at its address, with what
    * the user had entered.
    */
  def remake(): Unit = {
    val _ = act { }
    leave()
    token = Unknown
    look()
    waitFor("The page has not come again")(token != Unknown && undone.isEmpty || over)
  }

  /** The user loads the page again. What it remembers is there then, if the server's settings have it kept. */
  def reload(): Unit = {
    val _ = act { }
    leave()
    token = ""
    edits.clear()
    look()
    waitFor("The page has not come again")(token.nonEmpty || over)
  }

  /** Nobody does anything for very long. Answers whether the server has parked the page by that, which it does not where the page
    * said [[RemoteUi.keepOpen]].
    */
  def leaveAlone(): Boolean = {
    act {
      wire.nn.send(s"""{"ping":1,"idle":$VeryLong,"hidden":$VeryLong}""")
      tell(_.raw(",\"type\":\"#\""))
    }
    parked
  }

  /** The user is there again, and has the page that the server has parked. What they had entered is there again. */
  def wake(): Unit = if (parked) {
    parked = false
    token = Unknown
    look()
    waitFor("The page has not come again")(token != Unknown && undone.isEmpty || over)
  }

  /** Closes the window. */
  def close(): Unit = {
    leave()
    isAway = true
    over = true
  }

  /** The page ends by that, and gives its browser what the next one needs. */
  private def leave(): Unit = if (wire != null) {
    val before = isAway
    isAway = true
    wire.nn.send("""{"leave":1}""")
    waitFor("The page has not ended")(wire == null)
    isAway = before
  }

  private def disconnect(): Unit = if (wire != null) {
    wire.nn.close()
    wire = null
    come = new LinkedBlockingQueue
  }

  // ------------------------------------------------------------------------------------------------- what its user does

  private[testkit] def click(element: Element, shift: Boolean, ctrl: Boolean): Unit = act {
    require(element, "click")
    val keys = Seq("shift" -> shift, "ctrl" -> ctrl).filter(_._2).map(_._1 -> 1) :+ ("button" -> 0)
    happen(element, "pointerdown", keys*)
    happen(element, "mousedown", keys*)
    focusOn(pathOf(element).find(isFocusable).orNull)
    happen(element, "pointerup", keys*)
    happen(element, "mouseup", keys*)
    activate(element, keys)
  }

  /** The click, and what the browser does by it. */
  private def activate(element: Element, keys: Seq[(String, Any)]): Unit = {
    val isTick  = isControl(element) && isTicked(element)
    val before  = element.properties.get("checked")
    val isRadio = element.attribute("type") == "radio"
    if (isTick) element.properties("checked") = isRadio || !before.contains(true)
    val isKept = !happen(element, "click", keys*)
    if (isTick) {
      if (isKept) element.properties("checked") = before.getOrElse(false)
      else if (!element.properties.get("checked").contains(before.getOrElse(false))) {
        if (isRadio) radiosOf(element).filterNot(_ eq element).foreach { other => other.properties("checked") = false; note(other) }
        changed(element)
        val _ = happen(element, "change")
      }
    } else if (!isKept) {
      val label = pathOf(element).find(_.tag == "label").flatMap(label => controls.find(labelsOf(_).contains(label)))
      pathOf(element).find(near => near.tag == "button" || near.tag == "input" || near.tag == "a" && near.attributes.contains("href")) match {
        case Some(link) if link.tag == "a"                             => follow(link.attribute("href"))
        case Some(button) if isControl(button) || !isSubmit(button)    => ()
        case Some(button)                                              => formOf(button).foreach(submit)
        case None                                                      => label.filterNot(isDisabled).foreach(control => if (isTicked(control)) activate(control, Nil) else focusOn(control))
      }
    }
  }

  /** To another place on the page the browser goes by itself, and tells the page where it is by then. */
  private def follow(link: String): Unit = {
    val here  = entries(entry).takeWhile(_ != '#')
    val place = link.dropWhile(_ != '#')
    if (place.isEmpty || !link.startsWith("#") && link.stripSuffix(place) != here) leave(s"to $link")
    else if (entries(entry) != here + place) {
      entries = entries.take(entry + 1) :+ (here + place)
      go(entry + 1)
    }
  }

  private[testkit] def enter(field: Element, text: String): Unit = act {
    require(field, "type into")
    if (field.tag != "textarea" && !isIsland(field) && (field.tag != "input" || isTicked(field))) throw new AssertionError(s"Nobody can type into ${name(field)}.")
    if (field.attributes.contains("readonly") || field.properties.get("readOnly").contains(true)) throw new AssertionError(s"${name(field)} is read only.")
    focusOn(field)
    field.properties("value") = text
    changed(field)
  }

  private[testkit] def choose(field: Element, option: String): Unit = act {
    require(field, "choose in")
    val chosen = field.descendants.filter(_.tag == "option").find(known => textOf(known) == option || known.attribute("value") == option)
      .getOrElse(throw new AssertionError(s"${name(field)} has no '$option'."))
    focusOn(field)
    field.properties("value") = chosen.attributes.getOrElse("value", textOf(chosen))
    valueBefore = field.properties("value")
    changed(field)
    val _ = happen(field, "change")
  }

  private[testkit] def attach(field: Element, files: Seq[TestFile]): Unit = {
    act(require(field, "give a file to"))
    val address = field.attributes.getOrElse("data-ui-upload", throw new AssertionError(s"Nobody can give a file to ${name(field)}: it is no FileUpload."))
    if (files.size > 1 && !field.attributes.contains("multiple")) throw new AssertionError(s"${name(field)} takes one file at a time.")
    files.foreach(server.upload(address, _))
    look()
  }

  private[testkit] def press(element: Element, key: String, shift: Boolean, ctrl: Boolean, alt: Boolean): Unit = act {
    require(element, "press a key in")
    if (isFocusable(element)) focusOn(element)
    val details = ("key" -> key) +: Seq("shift" -> shift, "ctrl" -> ctrl, "alt" -> alt).filter(_._2).map(_._1 -> 1)
    val goesOn  = happen(element, "keydown", details*)
    if (goesOn && key == "Enter" && element.tag == "input") {
      leaveValue()
      formOf(element).foreach { form =>
        form.descendants.find(inner => isSubmit(inner)) match {
          case Some(button) => if (!isDisabled(button)) activate(button, Nil)
          case None         => submit(form)
        }
      }
    } else if (goesOn && (key == "Enter" || key == " ") && (element.tag == "button" || element.tag == "a")) activate(element, Nil)
    val _ = happen(element, "keyup", details*)
  }

  private[testkit] def scroll(element: Element, top: Double): Unit = act {
    require(element, "scroll")
    val _ = happen(element, "scroll", isBubbling = false, "top" -> top)
  }

  private[testkit] def fire(element: Element, event: String, detail: String): Unit = act {
    require(element, s"fire $event at")
    val _ = happen(element, event, (if (detail.isEmpty) Nil else Seq("data" -> detail))*)
  }

  private def submit(form: Element): Unit = if (happen(form, "submit")) leave("by sending a form")

  /** The browser would load another document. */
  private def leave(how: String): Unit = throw new AssertionError(s"The browser leaves the page $how, which a test does with its TestBrowser.")

  private def changed(field: Element): Unit = {
    note(field)
    val _ = happen(field, "input")
  }

  private def note(field: Element): Unit = {
    typed += field
    edits(field) = valueOf(field)
  }

  private def focusOn(next: Element | Null): Unit = if (!(focused eq next)) {
    leaveValue()
    val before = focused
    focused = next
    if (before != null && has(before.nn)) {
      happen(before.nn, "blur", isBubbling = false)
      happen(before.nn, "focusout")
    }
    if (next != null) {
      valueBefore = valueOf(next.nn)
      happen(next.nn, "focus", isBubbling = false)
      happen(next.nn, "focusin")
    }
  }

  /** A field says that it has changed when the user is done with it. */
  private def leaveValue(): Unit = if (focused != null && has(focused.nn) && isControl(focused.nn) && !isTicked(focused.nn) && valueOf(focused.nn) != valueBefore) {
    valueBefore = valueOf(focused.nn)
    val _ = happen(focused.nn, "change")
  }

  private def happen(target: Element, kind: String, details: (String, Any)*): Boolean = happen(target, kind, isBubbling = true, details*)

  /** An event, as the browser has it: it does what the rules of the page's listeners say, and tells the page if one of them wants the
    * event. Answers whether the browser goes on with what it always does.
    */
  private def happen(target: Element, kind: String, isBubbling: Boolean, details: (String, Any)*): Boolean = {
    var isWanted    = false
    var isStopped   = false
    var isPrevented = false
    val refused     = mutable.ArrayBuffer.empty[(Int, String)]

    def is(name: String): Boolean = details.exists((known, value) => known == name && value != 0)
    def key: String               = details.collectFirst { case ("key", value) => value.toString }.getOrElse("")

    def isFor(flags: Int, keys: Seq[Any], element: Element, isOnIt: Boolean): Boolean = {
      def allows(flag: Int, isFine: => Boolean): Boolean = (flags & flag) == 0 || isFine
      (keys.isEmpty || keys.contains(key)) &&
      allows(EventRule.Plain, !isPrevented && !is("alt") && !is("ctrl")) &&
      allows(EventRule.Primary, !isPrevented && !is("alt") && !is("ctrl") && !is("shift") && !is("button")) &&
      allows(EventRule.NoAlt, !isPrevented && !is("alt")) &&
      allows(EventRule.Shortcut, is("ctrl")) &&
      allows(EventRule.OnlySelf, isOnIt) &&
      allows(EventRule.OnAppLink, element.attribute("href").startsWith("/") && element.attribute("target").isEmpty)
    }

    def reach(element: Element, isWindow: Boolean): Unit = element.rules(kind).foreach { rule =>
      val flags = rule(0).asInstanceOf[Number].intValue
      val keys  = rule.lift(1).fold(Nil)(_.asInstanceOf[Seq[Any]])
      if (((flags & RemoteElement.AtWindow) != 0) == isWindow && isFor(flags, keys, element, !isWindow && (element eq target))) {
        val ignored = rule.lift(2).fold("")(_.toString)
        // What it comes from is inside the listening element, which is not meant itself.
        val inside = if (isWindow) pathOf(target) else pathOf(target).takeWhile(_ ne element)
        if (ignored.nonEmpty && inside.exists(Selector.matches(ignored, _))) refused += (if (isWindow) -mirror.numberOf(element) else mirror.numberOf(element)) -> ignored
        else {
          isWanted ||= (flags & EventRule.Silent) == 0
          isPrevented ||= (flags & EventRule.Prevent) != 0
          isStopped ||= (flags & EventRule.Stop) != 0
        }
      }
    }

    val way = pathOf(target).iterator
    while (way.hasNext && !isStopped) {
      reach(way.next(), isWindow = false)
      if (!isBubbling) isStopped = true
    }
    if (!isStopped) mirror.root.descendants.foreach(reach(_, isWindow = true))

    if (isWanted) tell { out =>
      out.raw(",\"on\":").number(mirror.numberOf(target)).raw(",\"type\":").string(kind)
      if (!isBubbling) out.raw(",\"alone\":1")
      details.foreach((name, value) => out.raw(',').string(name).raw(':').value(value))
      if (refused.nonEmpty) out.raw(refused.map((number, why) => s"[$number,${new JsonText().string(why)}]").mkString(",\"not\":[", ",", "]"))
    }
    !isPrevented
  }

  // ------------------------------------------------------------------------------------------------------ the page's end

  /** Does something as the user, and waits until the page has answered. */
  private def act(does: => Unit): Unit = {
    look()
    if (over) throw new AssertionError("The page is over: its user is signed out.")
    if (parked) throw new AssertionError("The page is parked, since it was left alone. Its user is there again with `wake`.")
    does
    if (!isAway) waitFor("The page has not answered")(done >= said || over || parked)
  }

  private def tell(members: JsonText => Unit): Unit = {
    said += 1
    val out = new JsonText().raw("{\"n\":").number(said)
    members(out)
    val values = typed.toVector.filter(has)
    typed.clear()
    if (values.nonEmpty) {
      out.raw(",\"values\":")
      values.zipWithIndex.foreach { (control, i) => out.raw(if (i == 0) "[[" else ",[").number(mirror.numberOf(control)).raw(',').value(valueOf(control)).raw(']') }
      out.raw(']')
    }
    val text = out.raw('}').toString
    undone += said -> text
    if (wire != null && token.nonEmpty && token != Unknown) wire.nn.send(text)
  }

  private def connect(): Unit = {
    val mine = come
    wire = server.connect(text => mine.add(text), code => mine.add(code))
    val hello = new JsonText().raw("{\"open\":").string(entries(entry)).raw(",\"cookies\":").string(server.cookies)
    if (token.nonEmpty) hello.raw(",\"token\":").string(token).raw(",\"last\":").number(got)
    if (state.nonEmpty) hello.raw(",\"state\":").string(state)
    wire.nn.send(hello.raw('}').toString)
  }

  /** Takes in what has come, and connects again where the connection is lost, as a browser does by itself. */
  private[testkit] def look(): Unit = {
    var next = come.poll()
    while (next != null) {
      hear(next.nn)
      next = come.poll()
    }
    if (wire == null && !isAway && !over && !parked) connect()
  }

  private def waitFor(failure: String)(isSo: => Boolean): Unit = {
    val until = System.nanoTime + patience.toNanos
    look()
    while (!isSo) {
      if (System.nanoTime > until) throw new AssertionError(s"$failure within $patience. The page reads:\n${textOf(mirror.root).take(2000)}")
      val next = come.poll(20, TimeUnit.MILLISECONDS)
      if (next != null) hear(next.nn)
      look()
    }
  }

  private def hear(what: String | Int): Unit = what match {
    case Refused   => over = true; wire = null
    case code: Int => parked = code == Parked; wire = null; come = new LinkedBlockingQueue
    case text: String =>
      val message = Mirror.parse(text)
      def finish(): Unit = message.get("done").foreach { number =>
        done = number.asInstanceOf[Number].intValue
        undone.dropWhileInPlace(_._1 <= done)
      }
      if (message.contains("failed")) throw new AssertionError(s"The page at ${entries(entry)} cannot be made. Its server's log says why.")
      else if (message.contains("keep")) state = message("keep").toString
      else if (message.contains("resumed")) {
        finish()
        undone.foreach((_, event) => wire.nn.send(event))
      } else message.get("n").foreach { number =>
        val again = if (message.contains("tree")) begin(message) else Nil
        finish()
        message.get("do").foreach(mirror.follow)
        got = number.asInstanceOf[Number].intValue
        wire.nn.send(s"""{"seen":$got}""")
        again.filter((control, _) => formOf(control).forall(_.attribute("data-ui-entries") != "changed")).foreach { (control, value) =>
          control.properties(if (isTicked(control)) "checked" else "value") = value
          changed(control)
          happen(control, "change")
        }
        mirror.commands.toVector.foreach(obey)
        mirror.commands.clear()
      }
  }

  /** Another page, or the first. Answers what the user had entered in the one before, for the controls that are there again. */
  private def begin(message: Map[String, Any]): Seq[(Element, Any)] = {
    val entered = edits.toVector.filter((control, value) => has(control) && valueOf(control) == value)
    val before  = nameless(controls)
    token = message("token").toString
    said = 0
    done = 0
    undone.clear()
    typed.clear()
    edits.clear()
    focused = null
    mirror.begin(message("tree"))
    val now = nameless(controls).map(_.swap)
    entered.flatMap((control, value) => before.get(control).flatMap(now.get).filter(valueOf(_) != value).map(_ -> value))
  }

  /** The controls by what tells them apart, without those that nothing does. */
  private def nameless(controls: Seq[Element]): Map[Element, String] =
    controls.groupBy { control =>
      val form = formOf(control)
      Seq(control.tag, control.attribute("type"), control.attribute("name"), control.attribute("id"), if (isTicked(control)) control.attribute("value") else "") ++
        form.toSeq.flatMap(form => Seq(form.attribute("id"), form.attribute("name")))
    }.collect { case (name, Seq(control)) => control -> name.mkString(" ") }

  /** What the page asks the browser for. */
  private def obey(command: Vector[Any]): Unit = {
    def url: String = command(1).toString
    command.head match {
      case "u" => entries = entries.take(entry + 1) :+ url; entry += 1
      case "r" => entries = entries.updated(entry, url)
      case "b" =>
        if (entry > 0 && PageHistory.isPage(entries(entry - 1), url)) go(entry - 1)
        else { entries = entries.updated(entry, url); go(entry) }
      case "f" => focusOn(mirror.node(command(1).asInstanceOf[Number].intValue).asInstanceOf[Element])
      case "c" => server.keep(command(1).toString)
      case "d" => files += server.load(url)
      case _   => ()
    }
  }

  // -------------------------------------------------------------------------------------------------------- the document

  private[testkit] def has(element: Element): Boolean = mirror.numberOf(element) != 0

  private def controls: Seq[Element] = mirror.root.descendants.filter(isControl)

  private def found(isMeant: Element => Boolean): Seq[TestElement] = { look(); mirror.root.descendants.filter(isMeant).map(new TestElement(this, _)) }

  private def theOne(what: String)(isMeant: Element => Boolean): TestElement = {
    def now = found(element => isMeant(element) && !isHidden(element))
    waitFor(s"There is no $what")(now.nonEmpty)
    val all = now
    if (all.size > 1) throw new AssertionError(s"There are ${all.size} of $what: ${all.take(5).mkString(", ")}")
    all.head
  }

  private def isNamed(element: Element, name: String): Boolean =
    textOf(element) == name || element.attribute("aria-label") == name || element.tag == "input" && element.attribute("value") == name && isSubmit(element)

  private def labelsOf(control: Element): Seq[Element] = {
    val id = control.attribute("id")
    mirror.root.descendants.filter(label => label.tag == "label" && (id.nonEmpty && label.attribute("for") == id || label.descendants.exists(_ eq control)))
  }

  private def radiosOf(radio: Element): Seq[Element] =
    controls.filter(other => other.attribute("type") == "radio" && other.attribute("name") == radio.attribute("name") && formOf(other) == formOf(radio))

  private def require(element: Element, what: String): Unit = {
    def refuse(why: String) = throw new AssertionError(s"Nobody can $what ${name(element)}: it is $why.")
    if (!has(element)) refuse("not on the page any more")
    if (isHidden(element)) refuse("hidden")
    if (isDisabled(element)) refuse("disabled")
  }

  private def name(element: Element): String = new TestElement(this, element).toString
}

object TestPage {
  import Mirror.Element

  /** The page at `url` of an application's `ui`, without a server and its deployment. `caller` is who asks, as its endpoint would say. */
  def apply(ui: RemoteUi, url: String = "/", caller: Any = None): TestPage = new TestPage(new Memory(ui, caller), url)

  /** The way to a page's endpoint. */
  private[testkit] trait Wire {
    def send(text: String): Unit
    def close(): Unit
  }

  /** A page's server, and the cookies in which its lists keep where they are. */
  private[testkit] trait Server {

    /** Hands each message to `received`, and to `ended` the code with which the connection was closed. */
    def connect(received: String => Unit, ended: Int => Unit): Wire
    def cookies: String
    def keep(cookie: String): Unit

    /** The way of files, beside the connection. */
    def load(address: String): TestFile
    def upload(address: String, file: TestFile): Unit
  }

  /** The code of a page that is over for good. */
  private[testkit] final val Refused = 1008

  /** The code of a page that is parked. */
  private final val Parked = 4001

  /** Longer than any page waits for its user, in seconds. */
  private final val VeryLong = 1_000_000_000

  /** No server gives a page this name. */
  private final val Unknown = "unknown"

  /** The element and those around it, from the inside out. */
  private def pathOf(element: Element): Seq[Element] = Iterator.iterate[Element | Null](element)(_.nn.parent).takeWhile(_ != null).map(_.nn).toVector

  private def formOf(element: Element): Option[Element] = pathOf(element).find(_.tag == "form")
  private def isIsland(element: Element): Boolean       = element.tag.indexOf('-') > 0
  private def isControl(element: Element): Boolean      = element.tag == "input" || element.tag == "textarea" || element.tag == "select" || isIsland(element)
  private def isTicked(element: Element): Boolean       = element.attribute("type") == "checkbox" || element.attribute("type") == "radio"
  private def valueOf(element: Element): Any            = if (isTicked(element)) element.properties.get("checked").contains(true) else element.properties.getOrElse("value", "")
  private def isFocusable(element: Element): Boolean    = isControl(element) || element.tag == "button" || element.tag == "a" || element.attributes.contains("tabindex")

  private def isSubmit(element: Element): Boolean =
    element.tag == "button" && Set("", "submit").contains(element.attribute("type")) || element.tag == "input" && element.attribute("type") == "submit"

  private[testkit] def isDisabled(element: Element): Boolean =
    pathOf(element).exists(near => ((near eq element) || near.tag == "fieldset") && (near.attributes.contains("disabled") || near.properties.get("disabled").contains(true)))

  private def isHidden(element: Element): Boolean = pathOf(element).exists(isHiddenItself)
  private def isHiddenItself(element: Element): Boolean =
    element.attributes.contains("hidden") || element.styles.get("display").contains("none") || Unread(element.tag)

  private val Unread = Set("head", "script", "style", "template")
  private val Inline = Set("a", "abbr", "b", "bdi", "cite", "code", "em", "i", "kbd", "label", "mark", "q", "s", "small", "span", "strong", "sub", "sup", "time", "u", "var")

  /** What a user reads: each part on a line of its own, but for those that stand in a line. */
  private[testkit] def textOf(element: Element): String = {
    val out = new StringBuilder
    def read(node: Mirror.Node): Unit = node match {
      case text: Mirror.Text => out ++= text.text
      case inner: Element    =>
        if (!isHiddenItself(inner)) {
          val isLine = !Inline(inner.tag)
          if (isLine) out += '\n'
          inner.children.foreach(read)
          if (isLine) out += '\n'
        }
    }
    element.children.foreach(read)
    out.toString.linesIterator.map(_.trim.replaceAll("\\s+", " ")).filter(_.nonEmpty).mkString("\n")
  }
}
