package com.anjunar.scalaee.ui.remote.client

import com.anjunar.scalaee.ui.browser.{EventRule, Watch}
import org.scalajs.dom

import scala.scalajs.js
import scala.scalajs.js.JSStringOps.enableJSStringOps
import scala.scalajs.js.annotation.JSGlobal
import scala.scalajs.js.special.strictEquals

/** The way to the page's server: a WebSocket, or a test's pipe. */
trait Pipe extends js.Object {
  def send(text: String): Unit
  def close(): Unit
}

/** Shows a page that lives on a server and tells it what the user does (docs/ARCHITECTURE.md 16.4). It knows elements,
  * texts, attributes and events, and nothing of an application.
  *
  * This program goes to every visitor, so it is written on the browser's own types and functions: one collection of Scala's
  * library, or one exception that is caught, would be most of it.
  *
  * @param connect
  *   opens a way to the server. Its first argument is to be called when messages can be sent, the second with each
  *   message of the server, the third when the way is gone, with a WebSocket's code of the reason: 1008 says that the
  *   server has no page for this browser any more, or refuses it, 1009 that it has told more than the page takes, 1013 that
  *   there is no room for one now, 4001 that the page is parked, and 4002 that it fails again and again.
  * @param wake
  *   what the document waits for before it asks the server for its page: `sign` for a sign of its user, `touch` until they
  *   want something of it, `null` for nothing
  */
final class RemoteClient(
    document: dom.HTMLDocument,
    container: dom.Node,
    connect: js.Function3[js.Function0[Unit], js.Function1[String, Unit], js.Function1[Int, Unit], Pipe],
    wake: String = null
) {
  import RemoteClient.*

  private val window = document.defaultView

  private var pipe: Pipe = null
  private var isUp              = false
  // Whether the server has answered which page this is. Until then it is not told what the user does: it would take the
  // first event it hears of for the next one.
  private var isMet             = false
  // Whether this page is one no more: it would be told again what was too much, or fail again.
  private var isOver            = false
  private var token             = ""
  // How often in a row the way was lost, and since when there is a page on this one.
  private var losses            = 0
  private var metAt             = 0.0
  private var silence           = 0

  // The ways to the server that were opened until now, and the number of the one in use, or 0.
  private var ways = 0
  private var way  = 0

  // How often to come over a new way while the user does something, as the server says, and since when this one is there.
  private var renewEvery = 0
  private var reachedAt  = 0.0

  // When the user was last seen to do something, where the pointer was then, and since when the page is hidden.
  private var usedAt   = 0.0
  private var pointer  = ""
  private var hiddenAt = 0.0

  // Whether the server has no page of this one until its user is there, and the address that it had then. Whether it takes
  // more than a sign of them, and whether they have wanted something of it since.
  private var isParked   = false
  private var parkedAt   = ""
  private var needsTouch = wake == OnTouch
  private var isWanted   = false

  // What the user did while no page heard of it, and what they saw of it.
  private val held  = js.Array[dom.Event]()
  private var looks = js.Array[String]()

  // What the server calls each node, in the order in which both sides count them (16.3).
  private var nodes = new Native.Map[Int, dom.Node]
  private var last  = 0

  // The numbers of the last message from the server, of the last that it knows to be here, and of the last event to it, the
  // events that it is not done with, and the timer until which an event may say what is here.
  private var got     = 0
  private var proved  = 0
  private var proving = 0
  private var said   = 0
  private var done   = 0
  private val undone = js.Array[Event]()

  // The controls whose value the server does not know yet, and the event types it wants to hear of.
  private val typed    = new Native.Set[dom.Element]
  private val listened = new Native.Set[String]

  // Events that come in runs, by what they are and where: a scroll, typing, or what a listener wants to hear less often.
  private val runs    = new Native.Map[String, Run]
  // The listeners that hear nothing more until the server is done with the event of this number.
  private val waiting = new Native.Map[String, Int]

  // What the server said of listeners, in the order in which both sides count it, and the elements that listen at the window.
  private val rules    = js.Array[Rule]()
  private val atWindow = new Native.Set[dom.Node]

  // What the server wants to be looked after, by its number, and what there is to tell of it: all that changed at a time
  // is one event.
  private val watches = new Native.Map[Int, Looking]
  private val news    = new Native.Map[Int, js.Array[Double]]
  // Those of a size that is not told yet. The browser tells of it at the end of a frame, after the scrolling that the same
  // rows have caused: a page that hears of that first would let go of a row whose height it never gets to know.
  private val unseen  = new Native.Set[Looking]
  private val sizes   = new dom.ResizeObserver((entries, _) => {
    each(entries) { entry =>
      each(watching(entry.target)) { looking =>
        if (looking.kind != Watch.Visible) {
          if (looking.kind == Watch.Viewport) stay(looking)
          measure(looking)
        }
      }
    }
    // What was not shown until now had no place to tell.
    each(entries)(entry => tellPlace(entry.target))
    tellNews()
  })
  private val sights = new dom.IntersectionObserver(
    (entries, _) => {
      each(entries) { entry =>
        each(watching(entry.target))(looking => if (looking.kind == Watch.Visible) report(looking, js.Array(if (entry.isIntersecting) 1 else 0)))
      }
      tellNews()
    },
    new dom.IntersectionObserverInit {}
  )

  private val uploads = new Uploads

  private val dragging = new Dragging(window, (looking, found) => { report(looking, found); tellNews() }, () => release())

  // Where Back or Forward led to: the scroll position to restore once event `backAt` is done.
  private var backAt = 0
  private var backTo = 0.0

  def start(): Unit = {
    dragging.listen()
    val changed: js.Function1[dom.Event, Unit] = event => {
      noteTyped(event.target)
      if (isForPage(event)) want()
    }
    window.addEventListener("input", changed, true)
    window.addEventListener("change", changed, true)
    // What was typed before this program ran, or what the browser filled in.
    each(controls())(control => if (isEdited(control)) of(control).edited = true)

    window.addEventListener("popstate", (event: dom.PopStateEvent) => {
      if (isParked) {
        // To a place on it the browser goes by itself.
        if (parkedAt != address) come()
      } else if (token != "") {
        val state = event.state.asInstanceOf[js.Dynamic]
        moved(if (state != null && !js.isUndefined(state.y)) state.y.asInstanceOf[Double] else -1)
      }
    })
    window.addEventListener("pagehide", (_: dom.Event) => {
      if (isUp) {
        release()
        write(js.Dynamic.literal(leave = 1))
        park("parked")
        pipe.close()
      }
    })
    // Back in a page that the browser kept while another one was shown.
    window.addEventListener("pageshow", (event: dom.Event) => if (event.asInstanceOf[js.Dynamic].persisted.asInstanceOf[Boolean]) show())
    document.addEventListener("visibilitychange", (_: dom.Event) => if (isHidden) hiddenAt = now else show())
    window.addEventListener("pointerdown", (event: dom.PointerEvent) =>
      if (event.button == 0) watches.forEach((looking, _) => if (looking.nodes(0).contains(event.target.asInstanceOf[dom.Node])) dragging.begin(looking, event)))
    // The windows stay in sight.
    window.addEventListener("resize", (_: dom.Event) => {
      watches.forEach((looking, _) => if (looking.kind == Watch.Window) measure(looking, isInDoubt = true))
      tellNews()
    })
    window.addEventListener("online", (_: dom.Event) => if (!isUp && !isParked) come())
    each(js.Array("pointermove", "pointerdown", "keydown", "wheel"))(kind => window.addEventListener(kind, notice, true))
    each(js.Array("click", "submit"))(kind => window.addEventListener(kind, hold))
    // A list has no more than its first rows without its page.
    window.addEventListener("scroll", (event: dom.Event) => if (isParked && isInside(event.target, Lists, null)) want(), true)
    window.setInterval(() => tick(), PingEvery)
    // What was entered before a reload is for the user to see.
    if (wake == null || kept(_.getItem(StateKey)) != null) come() else park("parked")
  }

  private def now: Double = window.performance.now()

  // ---------------------------------------------------------------------------------------------------- the parked page

  /** The server has no page of this one until its user is there, who reads on in what is shown. */
  private def park(name: String): Unit = {
    isParked = true
    parkedAt = address
    state(name)
  }

  /** Any sign of the user. Browsers tell of a pointer that moves also when something moves under it. */
  private val notice: js.Function1[dom.Event, Unit] = event => {
    val source = event.asInstanceOf[js.Dynamic]
    val before = pointer
    val moves  = event.`type` == "pointermove"
    if (moves) pointer = source.clientX.toString + " " + source.clientY
    if (!moves || before != "" && before != pointer) {
      usedAt = now
      if (isParked && !needsTouch) come()
    }
  }

  /** The user wants something of the page. */
  private def want(): Unit = if (!isMet) {
    isWanted = true
    if (isParked) come()
  }

  /** The page is seen again. One that did not wait for its user at first does not now. */
  private def show(): Unit = {
    usedAt = now
    if (isParked && wake == null) come()
  }

  private def isHidden: Boolean = isTrue(document.asInstanceOf[js.Dynamic].hidden)

  /** Whether a page would have to do with `event`. One in an island is its program's, which works without the page, unless the page listens
    * to that island, or for such an event around it. Of a page that has not lived yet the server's first answer says that.
    */
  private def isForPage(event: dom.Event): Boolean = {
    val kind       = event.`type`
    var node       = event.target.asInstanceOf[dom.Node]
    var isInIsland = false
    var isHeard    = last == 0 && isInside(event.target, s"[data-ui-hears~='*'],[data-ui-hears~=$kind]", null)
    while (node != null) {
      val isOne = isIsland(node)
      if (isOne) isInIsland = true
      each(rulesOf(node))(rule => if ((isOne || strictEquals(rule(0), kind)) && isForServer(rule)) isHeard = true)
      node = node.parentNode
    }
    isHeard || !isInIsland
  }

  /** Keeps what the page is to answer until there is one: a click that is not the browser's as at a link, and a form that is not sent to an
    * address.
    */
  private val hold: js.Function1[dom.Event, Unit] = event =>
    if (!isMet && !isOver && container.contains(event.target.asInstanceOf[dom.Node]) && (event.defaultPrevented || !isInside(event.target, "a[href],form[action]", null)) && isForPage(event)) {
      if (event.`type` == "submit") event.preventDefault()
      held.push(event)
      want()
    }

  /** Tells the new page what it could not hear of, unless something else is there by now: a button may be that of another row. */
  private def repeatHeld(): Unit = {
    val same = held.asInstanceOf[js.Dynamic].filter(((event: dom.Event, i: Int) => looksOf(event) == looks(i)): js.Function2[dom.Event, Int, Boolean])
    held.length = 0
    each(same.asInstanceOf[js.Array[dom.Event]])(event => hand(event, knownAt(event), wasPrevented = false))
  }

  /** What the user saw where `event` was: its target, and each element around that which has others like it beside it, as a row has. All of
    * it, if the page has lived: the new one may be in another state.
    */
  private def looksOf(event: dom.Event): String = {
    var node  = event.target.asInstanceOf[dom.Element]
    var found = if (document.contains(node)) contentOf(node) else ""
    while (node != null) {
      val around = node.asInstanceOf[js.Dynamic].parentElement.asInstanceOf[dom.Element]
      if (if (node eq document.body) hasLived else around != null && hasLike(node, around)) found += contentOf(node)
      node = around
    }
    found
  }

  private def hasLike(node: dom.Element, around: dom.Element): Boolean =
    listed[dom.Element](around.children).asInstanceOf[js.Dynamic]
      .some(((other: dom.Element) => (other ne node) && kindOf(other) == kindOf(node)): js.Function1[dom.Element, Boolean]).asInstanceOf[Boolean]

  /** Rows have a class in common, if they have any, and those that are chosen another one after it. */
  private def kindOf(node: dom.Element): String = node.nodeName + " " + node.asInstanceOf[js.Dynamic].classList.selectDynamic("0")

  /** What tells an element from another one: its texts, what is said by attributes, and what is entered in it. The text in a `textarea` is
    * the one that it had at first.
    */
  private def contentOf(node: dom.Element): String =
    mapped(js.Array(node).concat(listed[dom.Element](node.querySelectorAll("*")))) { (one: js.Dynamic) =>
      val texts = listed[dom.Node](one.childNodes).asInstanceOf[js.Dynamic]
        .filter(((child: dom.Node) => child.nodeType == 3 && !strictEquals(one.nodeName, "TEXTAREA")): js.Function1[dom.Node, Boolean])
      js.Array[js.Any](one.value, one.checked, one.href, one.src, one.title, one.ariaLabel, mapped(texts)((text: dom.Node) => text.nodeValue).join(""))
    }.join()

  /** The browser is at another address of the page's, whose place is `y`, or not known. */
  private def moved(y: Double): Unit = {
    release()
    tell(js.Dynamic.literal(url = here).asInstanceOf[Event])
    backAt = said
    backTo = y
  }

  private def address: String = window.location.pathname + window.location.search

  private def here: String = address + window.location.hash

  // -------------------------------------------------------------------------------------------------- the connection

  private def come(): Unit =
    if (pipe == null && !isOver) {
      isParked = false
      state("connecting")
      pipe = reach()
    }

  /** Opens a way to the server. Where there is one already, it goes on until the new one is there and takes its place. */
  private def reach(): Pipe = {
    ways += 1
    val mine       = ways
    var next: Pipe = null
    if (pipe == null) way = mine
    next = connect(
      () => {
        way = mine
        if (pipe != null && (pipe ne next)) pipe.close()
        pipe = next
        isUp = true
        isMet = false
        silence = 0
        reachedAt = now
        // Of the cookies those alone that lists of the page keep for the next visit.
        val cookies = document.cookie.asInstanceOf[js.Dynamic].`match`(new js.RegExp("ui-crawl-[^;]+", "g"))
        val message = js.Dynamic.literal(open = here)
        if (cookies != null) message.cookies = cookies.join("; ")
        if (token != "") {
          message.token = token
          message.last = got
        }
        // What the server had this tab keep for a page that is made again.
        val state = kept(_.getItem(StateKey))
        if (state != null) message.state = state
        write(message)
      },
      text =>
        if (way == mine) {
          silence = 0
          receive(js.JSON.parse(text).asInstanceOf[Message])
        },
      code =>
        if (way == mine) {
          val wasMet = isMet
          if (isStanding) losses = 0
          way = 0
          isUp = false
          isMet = false
          pipe = null
          if (isParked) () // It has left by itself.
          else if (code == Parked) park("parked")
          // There is no room. The user can read on, and it is not to be tried with every move of theirs.
          else if (code == Full && wake != null) {
            held.length = 0
            needsTouch = true
            park(if (isWanted) "busy" else "parked")
            isWanted = false
          }
          // The page is this browser's no more, since the user has signed out or another one is there: what is shown now is
          // the document's to say.
          else if (code == Refused && token != "") window.location.reload()
          else if (code == TooLong || code == Broken) {
            isOver = true
            token = ""
            state("over")
          } else {
            state("lost")
            // Longer each time, and not for everybody at once after a restart of the server. Where there was no room for the long texts of a
            // page, there is none a moment later.
            if (code == Full && wasMet && losses < 5) losses = 5
            val pause = Math.min(250 * Math.pow(2, losses), 15000) * (0.5 + Math.random())
            losses += 1
            window.setTimeout(() => come(), pause)
          }
        } else if (ways == mine) ways = way // The new one has not come about: the next tick tries again.
    )
    next
  }

  /** Whether the page has come about. One that comes and is gone at once has not, and the next one may be like it. */
  private def isStanding: Boolean = isMet && now - metAt >= Settled

  private def state(name: String): Unit = document.documentElement.setAttribute(StateAttribute, name)

  /** Sends a message, in parts if it is long: the server answers each of them, so that nobody loses patience over a slow line. */
  private def write(message: js.Any): Unit = {
    var text  = js.JSON.stringify(message)
    var parts = 0
    while (text.length > PartLength) {
      // Both halves of a character go together.
      val end = if ((text.charAt(PartLength - 1) & 0xfc00) == 0xd800) PartLength - 1 else PartLength
      pipe.send("+" + text.substring(0, end))
      text = text.substring(end)
      parts += 1
    }
    pipe.send(if (parts > 0) "=" + text else text)
  }

  /** Every 20 seconds: the server hears that somebody is there, and a dead connection is given up. One that is old is
    * replaced while the user does something: no message keeps the user's session alive, and the request does that a new
    * connection begins with.
    */
  private def tick(): Unit =
    if (isUp) {
      silence += 1
      if (isStanding) losses = 0
      if (silence > 2) pipe.close()
      else {
        val message = js.Dynamic.literal(ping = 1)
        // For how long nobody has used the page, or seen it: the server parks it when that is long enough, and nothing is on its way.
        if (undone.length == 0 && !uploads.isSending) {
          message.idle = secondsSince(usedAt)
          if (isHidden) message.hidden = secondsSince(hiddenAt)
        }
        write(message)
        if (usedAt > reachedAt && renewEvery > 0 && ways == way && now - reachedAt >= renewEvery) { val _ = reach() }
      }
    }

  private def secondsSince(time: Double): Double = Math.floor((now - time) / 1000)

  /** A message that this program cannot follow would leave the page wrong for good: it asks for the whole page then. */
  private def receive(message: Message): Unit = {
    var isFollowed = false
    try {
      follow(message)
      isFollowed = true
    } finally
      if (!isFollowed) {
        token = ""
        if (pipe != null) pipe.close()
      }
  }

  private def follow(message: Message): Unit =
    if (isTrue(message.failed)) {
      // A page that lived a moment ago cannot be made any more: the server's own answer says why.
      if (last > 0) window.location.reload()
    } else if (isDefined(message.keep)) kept { storage =>
      if (message.keep == "") storage.removeItem(StateKey) else storage.setItem(StateKey, known(message.keep))
      null
    }
    else if (isTrue(message.resumed)) {
      // The page is told of it with its events.
      held.length = 0
      finish(message.done.asInstanceOf[Int])
      welcome()
    } else if (isDefined(message.n)) {
      if (isDefined(message.done)) finish(known(message.done))
      if (isDefined(message.token)) {
        renewEvery = message.renew.getOrElse(0)
        token = known(message.token)
        begin(known(message.tree))
      }
      val active = document.activeElement
      val chosen = selection(active)
      if (isDefined(message.`do`)) each(known(message.`do`))(operation => operate(operation))
      keepFocus(active, chosen)
      got = known(message.n)
      // The next event says so as well. The first message is large, and a page does not send many more than these.
      if (isDefined(message.token) || got - proved >= MostUnproved) prove()
      else if (proving == 0) proving = window.setTimeout(() => prove(), ProveWithin)
      if (isDefined(message.token)) {
        welcome()
        repeatEdits()
        repeatHeld()
        // Files that were chosen before the page was there to take them.
        each(controls())(control => if (isFile(control)) uploads.take(control))
        // Where the lists of an earlier page are, or those of the server's first answer. One that is new may be where Firefox has had its
        // like before a reload, by the pixel: the page knows better which row that was.
        nodes.forEach { (node, _) =>
          if (isTrue(of(node).isMade) && hears(node, "scroll") && isMoved(node.asInstanceOf[dom.Element])) node.asInstanceOf[dom.Element].scrollTop = 0
          else tellPlace(node)
        }
      }
      restoreScroll()
    }

  /** The server may forget what is here. */
  private def prove(): Unit = {
    if (isUp && got > proved) write(js.Dynamic.literal(seen = got))
    isProved()
  }

  private def isProved(): Unit = {
    window.clearTimeout(proving)
    proving = 0
    proved = got
  }

  /** The page that Back or Forward led to may still load when the server is done with the event: then it is too short to
    * be scrolled there, and the next message may help, unless the user does something else by then.
    */
  private def restoreScroll(): Unit =
    if (backAt != 0 && done >= backAt) {
      if (backTo >= 0 && said == backAt) window.asInstanceOf[js.Dynamic].scrollTo(0, backTo)
      if (backTo < 0 || said != backAt || Math.abs(scrolled - backTo) < 2) backAt = 0
    }

  /** A browser may have no storage for this site, or no room in it. */
  private def kept(body: dom.Storage => String): String =
    try body(window.sessionStorage)
    catch { case _: Throwable => null }

  private def scrolled: Double = window.asInstanceOf[js.Dynamic].scrollY.asInstanceOf[Double]

  /** From here on the server is told what the user does, beginning with what it has not done yet. */
  private def welcome(): Unit = {
    metAt = now
    isMet = true
    isWanted = false
    each(undone)(event => write(event))
    state("connected")
  }

  /** The server is done with the events up to `number`. */
  private def finish(number: Int): Unit = {
    done = number
    while (undone.length > 0 && undone(0).n <= number) undone.shift()
    waiting.forEach((event, key) => if (event <= number) { val _ = waiting.delete(key) })
    runs.forEach { (run, key) =>
      if (run.event != null) attempt(run)
      else if (run.timer == 0 && run.told <= number) { val _ = runs.delete(key) }
    }
  }

  /** Tells `event` as its run allows, and of those that have to wait the newest only: once no other one has come for the time beyond
    * [[Pause]], or else at once and then every `pace` milliseconds, if the server is done with the one before by then.
    */
  private def tellInRun(key: String, event: Event, pace: Int): Unit = {
    val known = orNull(runs.get(key))
    val run   = if (known != null) known else new Run
    if (known == null) runs.set(key, run)
    run.event = event
    run.pace = pace
    if (pace >= Pause) rest(run, pace - Pause)
    attempt(run)
  }

  private def rest(run: Run, time: Int): Unit = {
    window.clearTimeout(run.timer)
    run.timer = window.setTimeout(() => {
      run.timer = 0
      attempt(run)
    }, time)
  }

  private def attempt(run: Run): Unit =
    if (run.timer == 0 && run.told <= done && run.event != null) {
      tellNow(run)
      if (run.pace > 0 && run.pace < Pause) rest(run, run.pace)
    }

  private def tellNow(run: Run): Unit = {
    val event = run.event
    run.event = null
    tell(event)
    run.told = said
  }

  /** Tells what waits: something else is to be told, and it happened before. */
  private def release(): Unit = runs.forEach((run, _) => if (run.event != null) tellNow(run))

  // ------------------------------------------------------------------------------------------------ the first tree

  // What the user has typed, taken along to the new page of a server that knows nothing of it: by the names of the
  // controls, where a name says which one is meant.
  private var edits = new Native.Map[String, Edit]
  // Whether there was a page before that one.
  private var hasLived = false

  /** Takes over the document that the server rendered, or what is left of an earlier page: what is as the tree has it
    * stays, with its focus; the rest is made.
    */
  private def begin(tree: js.Array[js.Any]): Unit = {
    dragging.stop(false)
    hasLived = last > 0
    looks = mapped(held)((event: dom.Event) => looksOf(event))
    edits = new Native.Map[String, Edit]
    each(controls()) { control =>
      val name = nameOf(control)
      // What was entered in an island before there was a page is no change to what the page has for it.
      val isEntered = isTrue(of(control).edited) && !(isIsland(control) && last == 0)
      if (edits.has(name) && (isEntered || edits.get(name) != null)) forgetHeld()
      edits.set(name, if (!edits.has(name) && isEntered) new Edit(valueOf(control), selection(control)) else null)
    }
    runs.forEach((run, _) => run.event = null)
    runs.clear()
    nodes.forEach { (node, _) =>
      of(node).said = js.undefined
      of(node).told = js.undefined
      of(node).rules = js.undefined
      of(node).place = js.undefined
      of(node).isMade = js.undefined
      of(node).watching = js.undefined
    }
    nodes = new Native.Map[Int, dom.Node]
    last = 0
    proved = 0
    said = 0
    done = 0
    undone.length = 0
    typed.clear()
    sizes.disconnect()
    sights.disconnect()
    watches.clear()
    unseen.clear()
    news.clear()
    atWindow.clear()
    rules.length = 0
    waiting.clear()
    backAt = 0
    number(container)
    // What the user has scrolled is where it was, though what is in it may be other rows by now.
    val places = js.Array[js.Function0[Unit]]()
    each(listed[dom.Element](container.asInstanceOf[dom.Element].querySelectorAll("*"))) { element =>
      val place = placeOf(element)
      if (place(0) != 0 || place(1) != 0) places.push { () =>
        element.scrollTop = place(0)
        element.scrollLeft = place(1)
      }
    }
    takeChildren(container, tree)
    each(places)(goBack => goBack())
  }

  private def number(node: dom.Node): Unit = {
    last += 1
    nodes.set(last, node)
    of(node).number = last
  }

  private def takeChildren(parent: dom.Node, wanted: js.Array[js.Any]): Unit =
    if (parent.nodeName == "HEAD") takeHead(parent, wanted)
    else {
      var next = nextOwn(parent.firstChild)
      each(wanted) { json =>
        if (next != null && isLike(next, json)) {
          val taken = next
          next = nextOwn(taken.nextSibling)
          take(taken, json)
        } else parent.insertBefore(make(json, parent), next)
      }
      while (next != null) {
        val gone = next
        next = nextOwn(gone.nextSibling)
        parent.removeChild(gone)
      }
    }

  /** The head is not the tree's alone, and its order means nothing: what is the tree's has a mark. */
  private def takeHead(head: dom.Node, wanted: js.Array[js.Any]): Unit = {
    val marked = new Native.Map[String, dom.Node]
    var node   = head.firstChild
    while (node != null) {
      val key = attributeOf(node, HeadMarker)
      if (key != null) marked.set(key, node)
      node = node.nextSibling
    }
    each(wanted) { json =>
      val key   = in(dictionary[String](json.asInstanceOf[js.Array[js.Any]], 1), HeadMarker)
      val found = orNull(marked.get(key))
      if (found != null && isLike(found, json)) {
        marked.delete(key)
        take(found, json)
      } else head.appendChild(make(json, head))
    }
    marked.forEach { (gone, _) => val _ = head.removeChild(gone) }
  }

  /** The next node that may be the tree's: the anchors of its first rendering and the document type are not. */
  private def nextOwn(from: dom.Node): dom.Node = {
    var node = from
    while (node != null && (node.nodeType == 8 || node.nodeType == 10)) {
      val passed = node
      node = passed.nextSibling
      if (passed.nodeType == 8) passed.parentNode.removeChild(passed)
    }
    node
  }

  private def attributeOf(node: dom.Node, name: String): String =
    if (node.nodeType == 1) node.asInstanceOf[dom.Element].getAttribute(name) else null

  private def isLike(node: dom.Node, json: js.Any): Boolean =
    if (js.typeOf(json) == "string") node.nodeType == 3
    else {
      val part = json.asInstanceOf[js.Array[js.Any]]
      node.nodeType == 1 && node.nodeName.toLowerCase == part(0).asInstanceOf[String].toLowerCase && {
        val wanted = dictionary[String](part, 1)
        def same(name: String): Boolean = strictEquals(attributeOf(node, name), if (has(wanted, name)) in(wanted, name) else null)
        same("id") && same("name") && same("type")
      }
    }

  private def take(node: dom.Node, json: js.Any): Unit = {
    number(node)
    if (js.typeOf(json) == "string") {
      val text = json.asInstanceOf[String]
      if (node.nodeValue != text) node.nodeValue = text
    } else {
      val part       = json.asInstanceOf[js.Array[js.Any]]
      val element    = node.asInstanceOf[dom.Element]
      val attributes = dictionary[String](part, 1)
      val properties = dictionary[js.Any](part, 4)
      val isFold     = element.nodeName == "DETAILS"
      each(element.asInstanceOf[js.Dynamic].getAttributeNames().asInstanceOf[js.Array[String]]) { name =>
        // An input's `value` attribute is what the server's first rendering made of its value, which is a property here. What its user has
        // opened is open.
        if (!has(attributes, name) && name != StateAttribute && !(name == "value" && element.nodeName == "INPUT") && !(name == "open" && isFold))
          element.removeAttribute(name)
      }
      setAttributes(element, attributes)
      val hasChildren = part.length > 2 && !strictEquals(part(2), 0)
      // What is in an island is its program's.
      if (element.nodeName != "TEXTAREA" && (hasChildren || !isIsland(element)))
        takeChildren(element, if (hasChildren) part(2).asInstanceOf[js.Array[js.Any]] else js.Array())
      // The page opens this one itself, and does so once it hears of the click: until then nothing is open.
      if (isFold && !has(attributes, "open")) {
        val summary = element.querySelector(":scope>summary")
        if (summary != null && hears(summary, "click")) element.removeAttribute("open")
      }
      setStyles(element, dictionary[String](part, 3))
      // One that the user has changed goes on as it is: with its text it would lose the cursor, and what can be undone.
      val goesOn = isIsland(element) && orNull(edits.get(nameOf(element))) != null && !isForUser(element)
      if (goesOn) typed.add(element)
      setProperties(element, properties, isNew = !goesOn)
      remember(element, properties)
      // What the tree says nothing of is as it is in a new element.
      if (isControl(element) && !isIsland(element)) {
        val control = element.asInstanceOf[js.Dynamic]
        if (isTick(element)) { if (!has(properties, "checked")) control.checked = control.defaultChecked }
        else if (!has(properties, "value") && element.nodeName != "SELECT" && !isFile(element)) control.value = control.defaultValue
        of(element).edited = false
      }
      listen(element, part(5))
    }
  }

  /** An element as the parser makes it: in the namespace of SVG from an `svg` on, and below a `foreignObject` in HTML's
    * again. The server does not say it, since where an element is says it too.
    */
  private def elementIn(parent: dom.Node, name: String): dom.Element =
    if (name == "svg" || parent.namespaceURI == Svg && parent.nodeName != "foreignObject") document.createElementNS(Svg, name)
    else document.createElement(name)

  private def make(json: js.Any, parent: dom.Node): dom.Node =
    js.typeOf(json) match {
      case "number" => known(nodes.get(json.asInstanceOf[Int]))
      case "string" =>
        val text = document.createTextNode(json.asInstanceOf[String])
        number(text)
        text
      case _ =>
        val part    = json.asInstanceOf[js.Array[js.Any]]
        val element = elementIn(parent, part(0).asInstanceOf[String])
        number(element)
        of(element).isMade = true
        setAttributes(element, dictionary[String](part, 1))
        if (part.length > 2 && !strictEquals(part(2), 0)) each(part(2).asInstanceOf[js.Array[js.Any]])(child => element.appendChild(make(child, element)))
        setStyles(element, dictionary[String](part, 3))
        setProperties(element, dictionary[js.Any](part, 4), isNew = true)
        remember(element, dictionary[js.Any](part, 4))
        if (part.length > 5) listen(element, part(5))
        element
    }

  private def dictionary[A](part: js.Array[js.Any], i: Int): js.Dictionary[A] =
    (if (part.length > i && !strictEquals(part(i), 0)) part(i) else new js.Object).asInstanceOf[js.Dictionary[A]]

  /** The member that is there; `js.Dictionary` itself is wrapped into a map for less. */
  private def in[A](values: js.Dictionary[A], name: String): A = values.asInstanceOf[js.Dynamic].selectDynamic(name).asInstanceOf[A]

  private def has(values: js.Dictionary[?], name: String): Boolean = !js.isUndefined(in(values, name))

  private def namesIn(values: js.Dictionary[?]): js.Array[String] = js.Dynamic.global.Object.keys(values).asInstanceOf[js.Array[String]]

  // -------------------------------------------------------------------------------------------------- the changes

  private def operate(operation: js.Array[js.Any]): Unit = {
    val kind = operation(0).asInstanceOf[String]
    if (kind == "u" || kind == "r") {
      val url = operation(1).asInstanceOf[String]
      if (kind == "u") {
        window.history.replaceState(js.Dynamic.literal(y = scrolled, from = cameFrom), "")
        window.history.pushState(js.Dynamic.literal(from = here), "", url)
      } else window.history.replaceState(window.history.state, "", url)
    } else if (kind == "b") {
      // To the entry that this one was made from, if that is the page that is wanted.
      val url = operation(1).asInstanceOf[String]
      if (js.typeOf(cameFrom) == "string" && isPage(cameFrom.asInstanceOf[String], url)) window.history.back()
      else {
        window.history.replaceState(window.history.state, "", url)
        moved(0)
      }
    } else if (kind == "y") {
      val id     = operation(1).asInstanceOf[String]
      val target = if (id == "") null else document.getElementById(id)
      if (target != null) target.scrollIntoView()
      else if (id == "") window.scrollTo(0, 0)
    } else if (kind == "c") document.cookie = operation(1).asInstanceOf[String]
    else if (kind == "d") {
      // The server says that it is to be saved; one that it cannot give is a failed download, and no other page.
      val link = document.createElement("a").asInstanceOf[dom.HTMLAnchorElement]
      link.href = operation(1).asInstanceOf[String]
      link.asInstanceOf[js.Dynamic].download = ""
      link.click()
    }
    else if (kind == "w") {
      val number = operation(1).asInstanceOf[Int]
      if (watches.has(number)) endWatch(known(watches.get(number)))
      if (operation.length > 2) {
        val numbers = if (js.Array.isArray(operation(operation.length - 1))) operation.pop().asInstanceOf[js.Array[Double]] else null
        val looking = new Looking(
          number, operation(2).asInstanceOf[Int], mapped(operation.asInstanceOf[js.Dynamic].slice(3))((at: Int) => known(nodes.get(at)).asInstanceOf[dom.HTMLElement]), numbers
        )
        watches.set(number, looking)
        each(looking.nodes) { node =>
          of(node).watching = watching(node).concat(js.Array(looking))
          // One that is looked at already is told once more.
          if (looking.kind == Watch.Visible) sights.observe(node)
          else if (looking.kind != Watch.Columns) {
            sizes.observe(node)
            unseen.add(looking)
          }
        }
        alignHeader(looking)
      }
    } else if (kind == "-") {
      var i = 1
      while (i < operation.length) {
        val node = known(nodes.get(operation(i).asInstanceOf[Int]))
        if (node.parentNode != null) node.parentNode.removeChild(node)
        forget(node)
        i += 1
      }
    } else {
      val node = known(nodes.get(operation(1).asInstanceOf[Int]))
      if (kind == "+") {
        val before = orNull(nodes.get(operation(2).asInstanceOf[Int]))
        each(operation(3).asInstanceOf[js.Array[js.Any]])(json => node.insertBefore(make(json, node), before))
      } else if (kind == "t") node.nodeValue = operation(2).asInstanceOf[String]
      else {
        val element = node.asInstanceOf[dom.Element]
        if (kind == "a") setAttributes(element, dictionary[String](operation, 2))
        else if (kind == "s") setStyles(element, dictionary[String](operation, 2))
        else if (kind == "p") setProperties(element, dictionary[js.Any](operation, 2), isNew = false)
        else if (kind == "l") listen(element, operation(2))
        else if (kind == "m") scroll(element, operation)
        else if (kind == "v") {
          if (operation.length > 2) {
            val around = known(nodes.get(operation(2).asInstanceOf[Int])).asInstanceOf[dom.Element]
            around.scrollTop += element.getBoundingClientRect().top - around.getBoundingClientRect().top
          } else element.asInstanceOf[js.Dynamic].scrollIntoView(js.Dynamic.literal(block = "nearest", inline = "nearest"))
        }
        else if (kind == "f") {
          element.asInstanceOf[js.Dynamic].focus(js.Dynamic.literal(preventScroll = true))
          if (operation.length > 2) element.asInstanceOf[js.Dynamic].select()
        }
      }
    }
  }

  private def cameFrom: js.Any = {
    val state = window.history.state.asInstanceOf[js.Dynamic]
    if (state == null) null else state.from
  }

  /** A place on a page is no other page, and a query matters only where `wanted` has one: `PageHistory.isPage`. */
  private def isPage(from: String, wanted: String): Boolean = {
    val shown = from.jsSplit("#")(0)
    val asked = wanted.jsSplit("#")(0)
    shown == asked || asked.indexOf("?") < 0 && shown.jsSplit("?")(0) == asked
  }

  /** Scrolls where the server wants. It hears of the place if the element is not where it thinks. */
  private def scroll(element: dom.Element, operation: js.Array[js.Any]): Unit = {
    def wanted(i: Int, now: Double): Double = if (operation(i) == null) now else operation(i).asInstanceOf[Double]
    val before = placeOf(element)
    val top    = wanted(2, before(0))
    val left   = wanted(3, before(1))
    element.scrollTop = top
    element.scrollLeft = left
    // An event that is on its way tells of an earlier place.
    if (runs.has("scroll " + numberOf(element))) scrolledTo(element)
    else {
      of(element).place = js.Array(top, left)
      tellPlace(element)
    }
  }

  /** Tells the server where `node` is, if it is listened to and somewhere else than the server knows. */
  private def tellPlace(node: dom.Node): Unit =
    if (hears(node, "scroll") && isMoved(node.asInstanceOf[dom.Element])) scrolledTo(node.asInstanceOf[dom.Element])

  private def isMoved(element: dom.Element): Boolean = {
    val known = of(element).place
    !isSame(if (isDefined(known)) known.asInstanceOf[js.Array[Double]] else js.Array(0, 0), placeOf(element))
  }

  private def placeOf(element: dom.Element): js.Array[Double] = js.Array(element.scrollTop, element.scrollLeft)

  private def isSame(one: js.Array[Double], other: js.Array[Double]): Boolean =
    Math.abs(one(0) - other(0)) < 1 && Math.abs(one(1) - other(1)) < 1

  /** Tells the server where `element` is, as an event of the browser's would. */
  private def scrolledTo(element: dom.Element): Unit = {
    val message = details(js.Dynamic.literal(`type` = "scroll", target = element).asInstanceOf[dom.Event])
    message.on = numberOf(element)
    tellInRun("scroll " + numberOf(element), message, 0)
  }

  private def forget(node: dom.Node): Unit = {
    if (isNumbered(node)) nodes.delete(numberOf(node))
    typed.delete(node.asInstanceOf[dom.Element])
    atWindow.delete(node)
    var child = node.firstChild
    while (child != null) {
      forget(child)
      child = child.nextSibling
    }
  }

  private def setAttributes(element: dom.Element, values: js.Dictionary[String]): Unit =
    each(namesIn(values)) { name =>
      val value = in(values, name)
      if (value == null) element.removeAttribute(name)
      else if (element.getAttribute(name) != value) element.setAttribute(name, value)
    }

  private def setStyles(element: dom.Element, values: js.Dictionary[String]): Unit =
    each(namesIn(values)) { name =>
      val style = element.asInstanceOf[dom.HTMLElement].style
      val value = in(values, name)
      if (isAhead(element, name)) ()
      else if (value == null) style.removeProperty(name)
      else if (style.getPropertyValue(name) != value) style.setProperty(name, value)
    }

  /** Whether the user has dragged this style of `element` to a value that the server did not know of yet: it hears of it, and says it then. */
  private def isAhead(element: dom.Element, style: String): Boolean =
    watching(element).asInstanceOf[js.Dynamic].some(((looking: Looking) =>
      dragging.sets(looking, element, style) &&
        (looking.kind == Watch.Window && dragging.isHeld(looking) || news.has(looking.number) || looking.toldBy > done)
    ): js.Function1[Looking, Boolean]).asInstanceOf[Boolean]

  /** Sets what the server wants, except for a value that the user has changed since: the server set it without knowing,
    * and hears of the user's next.
    */
  private def setProperties(element: dom.Element, values: js.Dictionary[js.Any], isNew: Boolean): Unit =
    each(namesIn(values)) { name =>
      val control = element.asInstanceOf[js.Dynamic]
      val isValue = name == "value" || name == "checked"
      val extra   = of(element)
      if (isNew || !isValue || !(typed.has(element) || isDefined(extra.told) && known(extra.told) > done)) {
        if (!strictEquals(control.selectDynamic(name), in(values, name))) control.updateDynamic(name)(in(values, name))
        if (isValue) extra.edited = false
      }
    }

  /** Of a long text that the server has given to a new field it is told what the user changes in it, as of one that it was told. */
  private def remember(field: dom.Element, values: js.Dictionary[js.Any]): Unit = {
    val text = if (has(values, "value")) in(values, "value") else in(values, "defaultValue")
    if (js.typeOf(text) == "string" && text.asInstanceOf[String].length >= LongText) of(field).said = text.asInstanceOf[String]
  }

  /** A node that moved has lost the focus. */
  private def keepFocus(active: dom.Element, chosen: js.Array[Int]): Unit =
    if (active != null && (document.activeElement ne active) && (document.activeElement eq document.body) && document.contains(active)) {
      active.asInstanceOf[js.Dynamic].focus(js.Dynamic.literal(preventScroll = true))
      select(active, chosen)
    }

  /** Where the caret is in the text field that has the focus; `null` in any other element. */
  private def selection(element: dom.Element): js.Array[Int] =
    if (element == null || (document.activeElement ne element)) null
    else {
      val field = element.asInstanceOf[js.Dynamic]
      if (js.typeOf(field.selectionStart) == "number") js.Array(field.selectionStart.asInstanceOf[Int], field.selectionEnd.asInstanceOf[Int])
      else null
    }

  private def select(element: dom.Element, chosen: js.Array[Int]): Unit =
    if (chosen != null) {
      val _ = element.asInstanceOf[js.Dynamic].setSelectionRange(chosen(0), chosen(1))
    }

  // ------------------------------------------------------------------------------------------------------ the user

  /** Those of the page, and not what is in its islands. */
  private def controls(): js.Array[dom.Element] =
    listed[dom.Element](container.asInstanceOf[dom.Element].querySelectorAll("input,textarea,select,[name]")).asInstanceOf[js.Dynamic]
      .filter(((element: dom.Element) => isControl(element) && (if (last == 0) !isInIsland(element) else isNumbered(element))): js.Function1[dom.Element, Boolean])
      .asInstanceOf[js.Array[dom.Element]]

  private def isInIsland(element: dom.Element): Boolean = {
    var node = element.parentNode
    while (node != null && !isIsland(node)) node = node.parentNode
    node != null
  }

  private def isControl(element: dom.Element): Boolean =
    element.nodeName == "INPUT" || element.nodeName == "TEXTAREA" || element.nodeName == "SELECT" || isIsland(element)

  /** An element that a program in the browser fills: a field that knows its `value`, if it has one. */
  private def isIsland(element: dom.Node): Boolean = element.nodeName.indexOf("-") > 0

  /** In a form whose record has changed meanwhile, which has the user's entries: the user decides. */
  private def isForUser(control: dom.Element): Boolean = control.closest("[data-ui-entries=changed]") != null

  private def isTick(element: dom.Element): Boolean = {
    val kind = element.asInstanceOf[js.Dynamic].`type`
    element.nodeName == "INPUT" && (strictEquals(kind, "checkbox") || strictEquals(kind, "radio"))
  }

  private def isFile(element: dom.Element): Boolean = strictEquals(element.asInstanceOf[js.Dynamic].`type`, "file")

  private def valueOf(element: dom.Element): js.Any = {
    val control = element.asInstanceOf[js.Dynamic]
    if (isTick(element)) control.checked else control.value
  }

  private def isEdited(element: dom.Element): Boolean = {
    val control = element.asInstanceOf[js.Dynamic]
    if (isIsland(element)) false
    else if (isTick(element)) !strictEquals(control.checked, control.defaultChecked)
    else if (element.nodeName == "SELECT")
      listed[js.Dynamic](control.options).asInstanceOf[js.Dynamic]
        .some(((option: js.Dynamic) => !strictEquals(option.selected, option.defaultSelected)): js.Function1[js.Dynamic, Boolean])
        .asInstanceOf[Boolean]
    else !strictEquals(control.value, control.defaultValue)
  }

  /** By its name and its form's, which two controls of a page may share: then it is not known by it. */
  private def nameOf(control: dom.Element): String = {
    val form = control.closest("form")
    control.nodeName + " " + control.getAttribute("type") + " " + control.getAttribute("name") + " " + control.id + " " +
      (if (isTick(control)) control.getAttribute("value") + " " else "") +
      (if (form == null) "" else form.id + " " + form.getAttribute("name"))
  }

  /** The new page does not get all that the user has entered, who would not do with the rest what they did, such as to save it. */
  private def forgetHeld(): Unit = held.length = 0

  /** What the user typed into the page before the server knew it, or into the one that is lost: typed again. */
  private def repeatEdits(): Unit = {
    val found = new Native.Map[String, dom.Element]
    each(controls()) { control =>
      val name = nameOf(control)
      found.set(name, if (found.has(name)) null else control)
    }
    edits.forEach { (edit, name) =>
      val control = orNull(found.get(name))
      if (edit != null && (control == null || isForUser(control))) forgetHeld()
    }
    found.forEach { (control, name) =>
      val edit = orNull(edits.get(name))
      val goesOn = control != null && typed.has(control)
      if (edit != null && control != null && (goesOn || !strictEquals(valueOf(control), edit.value)) && !isForUser(control)) {
        val target = control.asInstanceOf[js.Dynamic]
        if (!goesOn) {
          if (isTick(control)) target.checked = edit.value else target.value = edit.value
          select(control, edit.chosen)
        }
        control.dispatchEvent(new dom.Event("input", new dom.EventInit { bubbles = true }))
        control.dispatchEvent(new dom.Event("change", new dom.EventInit { bubbles = true }))
      }
    }
    edits.clear()
  }

  private def noteTyped(target: dom.EventTarget): Unit =
    target match {
      // A file is no value that the page could be told, or that could be given to another field.
      case element: dom.Element if isFile(element)    => uploads.take(element)
      case element: dom.Element if isControl(element) =>
        typed.add(element)
        of(element).edited = true
        // The one that is not chosen any more says nothing of its own.
        if (strictEquals(element.asInstanceOf[js.Dynamic].`type`, "radio"))
          each(controls()) { other =>
            if (isTick(other) && other.getAttribute("name") == element.getAttribute("name") && (other.closest("form") eq element.closest("form")))
              typed.add(other)
          }
      case _ => ()
    }

  /** One listener for each type at the window, which sees every event before anything else does. The rules are those of the
    * page's listeners: `[name, flags, keys, ignored, pace]`, the name alone, or the place of one that was said before.
    */
  private def listen(element: dom.Element, told: js.Any): Unit = {
    val all = mapped(if (js.isUndefined(told)) js.Array[js.Any]() else told)((rule: js.Any) =>
      if (js.typeOf(rule) == "number") rules(rule.asInstanceOf[Int])
      else {
        val made = if (js.typeOf(rule) == "string") js.Array[js.Any](rule, 0) else rule.asInstanceOf[Rule]
        rules.push(made)
        made
      }
    )
    of(element).rules = all
    atWindow.delete(element)
    each(all) { rule =>
      if (has(rule, AtWindow)) atWindow.add(element)
      hearOf(rule(0).asInstanceOf[String])
    }
  }

  private def hearOf(kind: String): Unit =
    if (!listened.has(kind)) {
      listened.add(kind)
      // Not passive, as a wheel's or a touch's would be at the window by default: it may prevent.
      window.asInstanceOf[js.Dynamic].addEventListener(kind, hear, js.Dynamic.literal(capture = true, passive = false))
    }

  private def rulesOf(node: dom.Node): js.Array[Rule] = (if (isDefined(of(node).rules)) of(node).rules else js.Array()).asInstanceOf[js.Array[Rule]]

  private def has(rule: Rule, flag: Int): Boolean = (rule(1).asInstanceOf[Int] & flag) != 0

  /** Whether the server hears of what `rule` is for, and not the browser alone does what it says. */
  private def isForServer(rule: Rule): Boolean = has(rule, EventRule.OneAtATime) || !has(rule, EventRule.Silent)

  private def hears(node: dom.Node, kind: String): Boolean =
    rulesOf(node).asInstanceOf[js.Dynamic].some(((rule: Rule) => strictEquals(rule(0), kind)): js.Function1[Rule, Boolean]).asInstanceOf[Boolean]

  /** The innermost node that the server knows where `event` was. */
  private def knownAt(event: dom.Event): dom.Node = {
    var node: dom.Node = event.target match {
      case node: dom.Node => node
      case _              => null
    }
    while (node != null && !isNumbered(node)) node = node.parentNode
    node
  }

  private val hear: js.Function1[dom.Event, Unit] = event => {
    val node = knownAt(event)
    // What happens in an island is its program's first, which may keep it for itself. The rest comes to the island's element.
    if (node == null || isFrom(event, node)) hand(event, node, event.defaultPrevented)
    else if (event.bubbles || (event.target eq node)) node.addEventListener(event.`type`, hearIsland)
  }

  private val hearIsland: js.Function1[dom.Event, Unit] = event => {
    val island = event.currentTarget.asInstanceOf[dom.Node]
    if (!isFrom(event, island) && isNumbered(island)) hand(event, island, event.defaultPrevented)
  }

  /** Whether nothing in `node` is where it happened, be it in a shadow tree. */
  private def isFrom(event: dom.Event, node: dom.Node): Boolean =
    event.asInstanceOf[js.Dynamic].composedPath().asInstanceOf[js.Array[js.Any]](0).asInstanceOf[AnyRef] eq node

  /** Does what the rules of the listeners say, from `target` out, the innermost node that the server knows, and tells the server if one
    * of them wants the event. It hands the event to its handlers by the same rules (`EventRule.at`).
    */
  private def hand(event: dom.Event, target: dom.Node, wasPrevented: Boolean): Unit = {
    val source      = event.asInstanceOf[js.Dynamic]
    var node        = target
    val isAt        = event.target eq window
    // How soon it is to be told: the soonest that one of the listeners wants, `Never` if none does.
    var pace        = Never
    var isStopped   = false
    var isPrevented = wasPrevented
    // What the server cannot know of the listeners that do not get it, and those that get no other one until it has answered.
    val refused     = js.Array[js.Any]()
    val once        = js.Array[String]()

    def isTold(name: String): Boolean = isTrue(source.selectDynamic(name))
    def isOther: Boolean              = isPrevented || isTold("altKey") || isTold("isComposing")
    def isHeld: Boolean               = isTold("ctrlKey") || isTold("metaKey")

    def isFor(rule: Rule, element: dom.Element, isOnIt: Boolean): Boolean = {
      def allows(flag: Int, isFine: => Boolean): Boolean = !has(rule, flag) || isFine
      val link                                           = element.getAttribute("href")
      val keys                                           = rule(2).asInstanceOf[js.Array[js.Any]]
      (rule.length < 3 || keys.length == 0 || isTrue(keys.asInstanceOf[js.Dynamic].includes(source.key))) &&
      allows(EventRule.Plain, !isOther && !isHeld) &&
      allows(EventRule.Primary, !isPrevented && !isTold("altKey") && !isHeld && !isTold("shiftKey") && !(source.button.asInstanceOf[Int] > 0)) &&
      allows(EventRule.NoRepeat, !isTold("repeat")) &&
      allows(EventRule.NoAlt, !isOther) &&
      allows(EventRule.Shortcut, isHeld) &&
      allows(EventRule.OnlySelf, isOnIt) &&
      allows(EventRule.OnAppLink, link != null && link.startsWith("/") && !isNamed(element.getAttribute("target")))
    }

    def reach(at: dom.Node, isOnIt: Boolean, isWindow: Boolean): Unit =
      each(rulesOf(at)) { rule =>
        val element = at.asInstanceOf[dom.Element]
        if (strictEquals(rule(0), event.`type`) && has(rule, AtWindow) == isWindow && isFor(rule, element, isOnIt)) {
          val place = if (isWindow) -numberOf(at) else numberOf(at)
          if (rule.length > 3 && isNamed(rule(3).asInstanceOf[String]) && isInside(event.target, rule(3).asInstanceOf[String], if (isWindow) null else element)) refused.push(js.Array[js.Any](place, rule(3)))
          else {
            val key = event.`type` + " " + place
            if (has(rule, EventRule.OneAtATime) && waiting.has(key)) refused.push(js.Array[js.Any](place, ""))
            else if (isForServer(rule)) {
              pace = Math.min(pace, paceOf(event, rule))
              if (has(rule, EventRule.OneAtATime)) once.push(key)
            }
            if (has(rule, EventRule.Prevent)) {
              isPrevented = true
              event.preventDefault()
            }
            if (has(rule, EventRule.Stop)) isStopped = true
          }
        }
      }

    while (node != null && !isStopped) {
      reach(node, node eq event.target, isWindow = false)
      if (!event.bubbles) isStopped = true
      node = node.parentNode
    }
    if (isAt || !isStopped) atWindow.forEach(element => reach(element, isAt, isWindow = true))

    if (event.`type` == "scroll") {
      watches.forEach((looking, _) => alignHeader(looking))
      watches.forEach((looking, _) => if (looking.nodes(0) eq event.target) remember(looking))
      // The echo of what the server did itself.
      if (!isMoved(target.asInstanceOf[dom.Element])) pace = Never
    }
    if (pace != Never) {
      if (isParked) want()
      val number  = if (target == null) 0 else numberOf(target)
      val message = details(event)
      message.on = number
      if (refused.length > 0) message.not = refused
      if (target != null && (event.target ne target)) message.inner = 1
      if (pace != Now) tellInRun(if (isFast(event) && event.`type` != "scroll") event.`type` else event.`type` + " " + number, message, pace)
      else {
        release()
        tell(message)
        each(once)(key => waiting.set(key, said))
      }
    }
  }

  /** How soon a listener wants an event that comes in a run, for [[tellInRun]]: as its rule says, and if that says nothing, typing in some steps
    * and what is faster than an answer as fast as those come. Any other event is told [[Now]].
    */
  private def paceOf(event: dom.Event, rule: Rule): Int =
    if (rule.length > 4) rule(4).asInstanceOf[Int] + (if (has(rule, EventRule.Debounce)) Pause else 0)
    else if (event.`type` == "input") TypingPace
    else if (isFast(event)) 0
    else Now

  private def isFast(event: dom.Event): Boolean = Fast.asInstanceOf[js.Dynamic].includes(event.`type`).asInstanceOf[Boolean]

  /** Whether an event at `target` comes from a match of `selector`, or from below one, and that is within `outer`, or
    * anywhere if there is none.
    */
  private def isInside(target: dom.EventTarget, selector: String, outer: dom.Element): Boolean = {
    val found = if (js.typeOf(target.asInstanceOf[js.Dynamic].closest) == "function") target.asInstanceOf[dom.Element].closest(selector) else null
    found != null && (outer == null || !found.contains(outer))
  }

  private def isNamed(text: String): Boolean = text != null && text != ""

  // ---------------------------------------------------------------------------------------------- what is looked after

  private def watching(node: dom.Node): js.Array[Looking] = {
    val all = of(node).watching
    if (isDefined(all)) known(all) else js.Array()
  }

  private def endWatch(looking: Looking): Unit = {
    if (dragging.isHeld(looking)) dragging.stop(false)
    watches.delete(looking.number)
    unseen.delete(looking)
    news.delete(looking.number)
    each(looking.nodes) { node =>
      val others = watching(node).asInstanceOf[js.Dynamic].filter(((other: Looking) => other ne looking): js.Function1[Looking, Boolean]).asInstanceOf[js.Array[Looking]]
      of(node).watching = others
      if (others.length == 0) {
        sizes.unobserve(node)
        sights.unobserve(node)
      }
    }
  }

  private def measure(looking: Looking, isInDoubt: Boolean = false): Unit = {
    val element = looking.nodes(0)
    unseen.delete(looking)
    if (looking.kind == Watch.NaturalWidth) report(looking, js.Array(dragging.widthFor(element, looking.numbers(0))))
    else if (looking.kind == Watch.Window) {
      // One that is not shown is nowhere, and one that the user has in their hands is told when they let go.
      if (element.offsetWidth > 0) {
        dragging.place(looking, isInDoubt)
        if (!dragging.isHeld(looking)) report(looking, dragging.placeOf(looking))
      }
    } else {
      val shown = element.getBoundingClientRect()
      report(looking, js.Array(exact(shown.width), exact(shown.height), element.clientWidth, element.clientHeight))
    }
  }

  private def report(looking: Looking, found: js.Array[Double]): Unit = {
    // A viewport that scrolls by itself has nothing above it.
    if (looking.kind == Watch.Viewport) found.push(-1)
    val text = found.join()
    if (text != looking.told) {
      looking.told = text
      news.set(looking.number, found)
    }
  }

  private def tellNews(): Unit =
    if (news.size > 0) tellInRun("#", js.Dynamic.literal("type" -> "#").asInstanceOf[Event], if (dragging.isHeld(null)) 0 else DragPace)

  /** A table's header goes along with its rows sideways. */
  private def alignHeader(looking: Looking): Unit =
    if (looking.kind == Watch.Columns) {
      hearOf("scroll")
      val rows = looking.nodes(1).querySelector(".ui-table-viewport")
      if (rows != null) looking.nodes(0).style.transform = "translateX(" + -rows.scrollLeft + "px)"
    }

  // What is seen of a list stays in its place when rows above it come, go or turn out higher. Most browsers do that by
  // themselves; for one that does not, the first row that is seen is kept, and where it is among the rows.
  private val isMovedByRows = !js.Dynamic.global.CSS.supports("overflow-anchor", "auto").asInstanceOf[Boolean]

  private def stay(looking: Looking): Unit =
    if (isMovedByRows) {
      val viewport = looking.nodes(0)
      if (looking.row != null && looking.row.isConnected && viewport.scrollTop > 0) {
        val distance = topIn(looking, looking.row) - looking.at
        if (Math.abs(distance) >= 0.5) viewport.scrollTop += distance
      }
      remember(looking)
    }

  private def remember(looking: Looking): Unit =
    if (isMovedByRows && looking.kind == Watch.Viewport) {
      val top = looking.nodes(0).getBoundingClientRect().top
      var row = looking.nodes(1).firstElementChild
      while (row != null && (row.getAttribute("aria-hidden") == "true" || row.getBoundingClientRect().bottom <= top)) row = row.nextElementSibling
      looking.row = row
      if (row != null) looking.at = topIn(looking, row)
    }

  private def topIn(looking: Looking, row: dom.Element): Double =
    row.getBoundingClientRect().top - looking.nodes(1).getBoundingClientRect().top

  private def exact(length: Double): Double = js.Math.round(length * 100) / 100

  private def details(event: dom.Event): Event = {
    val source  = event.asInstanceOf[js.Dynamic]
    val message = js.Dynamic.literal("type" -> event.`type`)
    // A member that says nothing is left out.
    def add(name: String, value: js.Any): Unit =
      if (value.asInstanceOf[js.Dynamic].unary_!.asInstanceOf[Boolean]) () else message.updateDynamic(name)(value)
    if (!isTrue(source.bubbles)) message.alone = 1
    if (js.typeOf(source.key) == "string") add("key", source.key)
    if (js.typeOf(source.code) == "string") add("code", source.code)
    if (js.typeOf(source.button) == "number") message.button = source.button
    add("x", source.clientX)
    add("y", source.clientY)
    add("alt", source.altKey)
    add("ctrl", source.ctrlKey)
    add("meta", source.metaKey)
    add("shift", source.shiftKey)
    add("repeat", source.repeat)
    add("composing", source.isComposing)
    val target = source.target
    if (event.`type` == "scroll") {
      add("top", target.scrollTop)
      add("left", target.scrollLeft)
      of(target.asInstanceOf[dom.Node]).place = placeOf(target.asInstanceOf[dom.Element])
    }
    // What a program says of an event of its own; those of the browser count clicks there.
    if (isDefined(source.detail) && source.detail != null && js.isUndefined(source.view))
      message.data = if (js.typeOf(source.detail) == "string") source.detail else js.JSON.stringify(source.detail)
    message.asInstanceOf[Event]
  }

  /** Tells the server an event, and with it the values that it does not know. Without a connection it waits. */
  private def tell(event: Event): Unit =
    if (token != "") {
      said += 1
      event.n = said
      val values = js.Array[js.Any]()
      typed.forEach { control =>
        // Its `input` brings the value, which an island may take long to write down.
        val run = if (isNumbered(control)) orNull(runs.get("input " + numberOf(control))) else null
        if (run == null || run.event == null) {
          typed.delete(control)
          if (isNumbered(control)) {
            values.push(written(control))
            of(control).told = said
          }
        }
      }
      if (values.length > 0) event.values = values
      unseen.forEach(looking => if (looking.nodes(0).getClientRects().length > 0) measure(looking))
      if (news.size > 0) {
        val found = js.Array[js.Any]()
        news.forEach { (numbers, number) =>
          known(watches.get(number)).toldBy = said
          found.push(js.Array[js.Any](number).concat(numbers.asInstanceOf[js.Array[js.Any]]))
        }
        news.clear()
        event.news = found
      }
      if (isMet && got > proved) {
        event.seen = got
        isProved()
      }
      undone.push(event)
      if (isMet) write(event)
    }

  /** `[number, value]`, or what is new in a text of which the server has been told a long one: how much of its beginning and of its end is
    * as it was, and what is between them.
    */
  private def written(control: dom.Element): js.Array[js.Any] = {
    val extra  = of(control)
    val number = numberOf(control)
    val value  = valueOf(control)
    val before = orNull(extra.said)
    if (js.typeOf(value) != "string") js.Array[js.Any](number, value)
    else {
      val text = value.asInstanceOf[String]
      extra.said = if (text.length < LongText) js.undefined else text
      if (before == null) js.Array[js.Any](number, text)
      else {
        val most  = Math.min(before.length, text.length)
        var start = 0
        while (start < most && before.charAt(start) == text.charAt(start)) start += 1
        var end = 0
        while (end < most - start && before.charAt(before.length - 1 - end) == text.charAt(text.length - 1 - end)) end += 1
        js.Array[js.Any](number, start, end, text.substring(start, text.length - end))
      }
    }
  }
}

private object Native {

  /** The engine's `Map` with its own methods; `js.Map` wraps it into a collection. */
  @js.native
  @JSGlobal("Map")
  final class Map[K, V] extends js.Object {
    def size: Int                                       = js.native
    def get(key: K): js.UndefOr[V]                      = js.native
    def set(key: K, value: V): this.type                = js.native
    def has(key: K): Boolean                            = js.native
    def delete(key: K): Boolean                         = js.native
    def clear(): Unit                                   = js.native
    def forEach(body: js.Function2[V, K, Unit]): Unit   = js.native
  }

  @js.native
  @JSGlobal("Set")
  final class Set[A] extends js.Object {
    def add(value: A): this.type                      = js.native
    def has(value: A): Boolean                        = js.native
    def delete(value: A): Boolean                     = js.native
    def clear(): Unit                                 = js.native
    def forEach(body: js.Function1[A, Unit]): Unit    = js.native
  }
}

object RemoteClient {

  /** An event to the server: its number, where it was, its type and what it says; before it the values and the watches that
    * have something new. `not` has the listeners that do not get it for a reason that the server cannot know.
    */
  trait Event extends js.Object {
    var n: Int
    var on: Int
    var values: js.Array[js.Any]
    var news: js.Array[js.Any]
    var not: js.Array[js.Any]
    var inner: Int
    var seen: Int
  }

  /** What a listener wants: its event's name, the flags of an `EventRule`, its keys, the selector that it ignores, and how many
    * milliseconds its pause or its interval has, if it is an island's.
    */
  private type Rule = js.Array[js.Any]

  /** Beside those flags: the listener is at the window. */
  private final val AtWindow = 1 << 20

  /** What the server wants to be looked after (`Watch`), and what it was told last, by which event. */
  private[client] final class Looking(val number: Int, val kind: Int, val nodes: js.Array[dom.HTMLElement], val numbers: js.Array[Double]) {
    var told: String     = ""
    var toldBy: Int      = 0
    var row: dom.Element = null
    var at: Double       = 0
    // Whether the user has moved it, if it is a window, and the style of the column that they made wider last.
    var isMoved: Boolean = false
    var style: String    = ""
  }

  /** A message of the server (16.3). */
  trait Message extends js.Object {
    val n: js.UndefOr[Int]
    val done: js.UndefOr[Int]
    val token: js.UndefOr[String]
    val tree: js.UndefOr[js.Array[js.Any]]
    val `do`: js.UndefOr[js.Array[js.Array[js.Any]]]
    val resumed: js.UndefOr[Boolean]
    val keep: js.UndefOr[String]
    val failed: js.UndefOr[Boolean]
    val renew: js.UndefOr[Int]
  }

  /** What this program keeps at a node. */
  private trait Extra extends js.Object {
    var number: js.UndefOr[Int]
    var rules: js.UndefOr[js.Array[Rule]]
    var watching: js.UndefOr[js.Array[Looking]]
    // The last event that told the value, and whether the user has changed it since the server set it.
    var told: js.UndefOr[Int]
    var edited: js.UndefOr[Boolean]
    // The text that the server has given it at first, or was told last, if it is long.
    var said: js.UndefOr[String]
    // Where the server knows it to be scrolled to; at the start where it is not.
    var place: js.UndefOr[js.Array[Double]]
    // Whether this program has made it, and not the server's first answer.
    var isMade: js.UndefOr[Boolean]
  }

  /** Events of one kind at one place: the newest if that is not told yet, the last that was, and the timer until whose end none is. */
  private final class Run {
    var event: Event = null
    var told: Int    = 0
    var timer: Int   = 0
    var pace: Int    = 0
  }

  // How soon an event is told, see `tellInRun`: beyond `Pause` it is the time in which no other one may come.
  private final val Now        = -1
  private final val TypingPace = 300
  private final val DragPace   = 100
  private final val Pause      = 1 << 30
  private final val Never      = Int.MaxValue

  private final class Edit(val value: js.Any, val chosen: js.Array[Int])

  private final val StateAttribute = "data-ui-remote"
  private final val StateKey       = "ui-remote-state"
  private final val HeadMarker     = "data-ui-head"
  private final val Svg            = "http://www.w3.org/2000/svg"
  private final val PingEvery      = 20000
  private final val ProveWithin    = 1000
  private final val MostUnproved   = 4

  /** A WebSocket's code for one that the server does not want. */
  final val Refused = 1008

  /** The server has no room for a page now. */
  private final val Full = 1013

  /** The server parks a page that nobody uses. */
  private final val Parked = 4001

  /** The page fails again and again, and so would another one. */
  private final val Broken = 4002

  /** After how many milliseconds a page has come about. */
  private final val Settled = 10000

  /** Of the documents that wait for more than a sign of their user. */
  private final val OnTouch = "touch"

  /** Where the rows of a list are scrolled. */
  private final val Lists = ".ui-virtual-list-viewport,.ui-data-grid-viewport,.ui-table-viewport"

  /** A WebSocket's code for more than the server takes. */
  private final val TooLong = 1009

  /** How much is sent at once. A server's limit is 64 KiB, and a character may have three bytes. */
  private final val PartLength = 16000

  /** From how many characters on a text is told by what is new in it: `Edited.LongText` on the server. */
  private final val LongText = 1024

  private val Fast = js.Array("scroll", "mousemove", "pointermove", "touchmove", "wheel", "drag", "dragover", "resize", "timeupdate")

  private def of(node: dom.Node): Extra = {
    val keep = node.asInstanceOf[js.Dynamic]
    if (js.isUndefined(keep.uiRemote)) keep.uiRemote = new js.Object
    keep.uiRemote.asInstanceOf[Extra]
  }

  private def isDefined(value: Any): Boolean = !js.isUndefined(value)
  private def listed[A](values: js.Any): js.Array[A] = js.Dynamic.global.Array.from(values).asInstanceOf[js.Array[A]]

  /** `Array.prototype.forEach`, where Scala's would bring its collections along. */
  private def each[A](values: js.Array[A])(body: js.Function1[A, Unit]): Unit = {
    val _ = values.asInstanceOf[js.Dynamic].forEach(body)
  }

  private def mapped[A, B](values: js.Any)(body: js.Function1[A, B]): js.Array[B] = values.asInstanceOf[js.Dynamic].map(body).asInstanceOf[js.Array[B]]

  private def isTrue(value: js.Any): Boolean = strictEquals(value, true)

  /** A value that was asked for before, without the exception that `get` has ready. */
  private def known[A](value: js.UndefOr[A]): A = value.asInstanceOf[A]
  private def orNull[A](value: js.UndefOr[A]): A = (if (js.isUndefined(value)) null else value).asInstanceOf[A]

  private def isNumbered(node: dom.Node): Boolean = isDefined(of(node).number)
  private def numberOf(node: dom.Node): Int       = known(of(node).number)
}
