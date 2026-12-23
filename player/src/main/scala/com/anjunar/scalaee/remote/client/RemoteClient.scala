package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.remote.internal.{RemoteVersion, RemoteWord}
import com.anjunar.scalaee.ui.remote.{Handover, LivePageView}
import org.scalajs.dom

import scala.scalajs.js

/** A browser window's connection to a page on the server (docs/ARCHITECTURE.md 6): it opens the page in `host`, goes on
  * after an interruption where it was, and says so when it cannot.
  *
  * `start` is what a document of the server's brought along, as JSON, or the address that gives it.
  *
  * A page that the server has no more, after a restart or because nobody has used it for long, is built again there with
  * what the browser has kept of it. What was shown stays until the new page can take its place (6.7).
  *
  * If the server has written the page's document into `host`, that is what is shown, until the page takes it over (6.8).
  * That may be at once or when the server says, with the first sign of the user or when they touch something (4.6). When
  * the server cannot take another page, the document stays, to be read, and tries it again.
  *
  * On `host` the attribute `data-remote-state` says how it stands: `connecting`, `connected`, `lost` while it tries to
  * come back, `parked` when the server has nothing of it until the user is there, `over` when it does not try any more.
  */
final class RemoteClient private (host: dom.Element, again: String, around: Place, document: RemoteClient.Start | Null) {
  import RemoteClient.*

  private var start: Start | Null          = null
  private var texts: js.Object             = new js.Object // of the last start: they are for when there is no server
  private var socket: dom.WebSocket | Null = null
  private var isOpen                       = false // the socket has said so
  private var isWelcome                    = false
  private var page                         = ""    // the server's name of it: only this window has it
  private var failures                     = 0
  private var isOver                       = false

  private var alive = "" // where to say that the user is there, and how often
  private var every = 0
  private var asked = 0.0 // the last request of this window's

  private var retry   = 0 // timers
  private var silence = 0
  private var telling = 0
  private var asking  = 0

  // The page's document, while the page is not there yet.
  private var served: Served | Null = {
    val written = if (document == null) null else Served.in(host)
    if (written == null) null else new Served(written, document.nn.length, document.nn.language, () => touch())
  }

  private var place  = if (served == null) host.appendChild(dom.document.createElement("div")).asInstanceOf[dom.Element] else served.nn.place
  private val notice = new Notice(host)
  private var view   = new LivePageView(place, around)

  // What the page would lose: encrypted by the server, and only for it to read.
  private val storage                    = "scala-ee-remote.state " + again + " " + around.name
  private var left                       = stored(storage)
  private var isLost                     = false // it was of no use
  private var isParked                   = false
  private val wakes                      = if (document == null) RemoteWord.OnSign else document.wake.getOrElse(RemoteWord.OnSign) // what wakes a document
  private var isWoken                    = false // and has not been there yet
  private var isTouched                  = false // since it is parked, the user wants something of the page
  private var refusedAt                  = 0.0
  private var pointer                    = -1.0 // where it was seen first
  private var before: Shown | Null       = null  // what the user sees until the page that is built again is there
  private var handover: Handover | Null  = null  // what of it has no place yet
  private var handoverUntil              = 0.0
  private var swapping                   = 0
  private var openedAt                   = 0.0

  around.moved = address => if (isOver) around.leave() else view.moved(address)

  private val uploads   = new Uploads(() => notice.show(text("failed"), null, FailureShown))
  private val listeners = new Listeners
  listeners.add(host, "change")(event => if (!isOver && served == null) uploads.take(event.target.asInstanceOf[js.Dynamic]))
  listeners.add(dom.window, "online offline")(_ => if (!isParked) wake())
  listeners.add(dom.document, "visibilitychange") { _ =>
    if (isWelcome) say(if (dom.document.hidden) RemoteWord.Hidden else RemoteWord.Visible)
    if (!dom.document.hidden) comeBack()
  }
  // Somebody is back who had not hidden the page, or is there at last.
  listeners.add(dom.window, "focus pointermove wheel touchstart pointerdown keydown")(event => if (isParked && !dom.document.hidden && isSign(event)) wake())
  listeners.add(dom.window, "wheel touchstart pointerdown keydown")(_ => if (handover != null) handover.nn.forgetScrolling())
  listeners.add(dom.window, "pagehide")(event => leave(event.asInstanceOf[js.Dynamic].persisted.asInstanceOf[Boolean]))
  listeners.add(dom.window, "pageshow")(event => if (event.asInstanceOf[js.Dynamic].persisted.asInstanceOf[Boolean]) comeBack())
  listeners.add(host, "pointerdown keydown input")(_ => use())
  private val ticking = dom.window.setInterval(() => if (isWelcome) probe(), PingEvery)

  private def later(delay: Double)(task: => Unit): Int = {
    val run: js.Function0[Any] = () => task
    dom.window.setTimeout(run, delay)
  }

  private def stopWaiting(): Unit = {
    dom.window.clearTimeout(retry)
    dom.window.clearTimeout(silence)
    retry = 0
    silence = 0
  }

  private def state(name: String): Unit = host.setAttribute("data-remote-state", name)

  // --- the connection ---------------------------------------------------------------------------------------------------

  private def begin(first: Start | Null): Unit = {
    if (first != null) take(first)
    // The document is all there, and the user goes on where they were in it.
    if (served != null) around.shown(isThere = true)
    val isAsleep = first != null && first.wake.isDefined
    // It has come without a ticket.
    if (isAsleep) start = null
    // Who has entered something here before finds it at once.
    if (isAsleep && (left.isEmpty || wakes == RemoteWord.Never)) {
      isParked = true
      state("parked")
    } else {
      state("connecting")
      connect()
    }
  }

  /** Whether this says that a human is there who is worth another try. */
  private def isSign(event: dom.Event): Boolean = {
    val kind     = event.`type`
    val isRested = js.Date.now() - refusedAt >= RefusedFor
    if (served == null) {
      if (kind == "pointerdown" || kind == "touchstart" || kind == "keydown") isTouched = true
      isTouched || isRested
    } else if (wakes != RemoteWord.OnSign || !isRested || kind == "focus") false
    else kind != "pointermove" || {
      // A browser says it as well when the page has come under a pointer that lies still.
      val place  = event.asInstanceOf[dom.MouseEvent].screenX * 100000 + event.asInstanceOf[dom.MouseEvent].screenY
      val isMove = pointer >= 0 && place != pointer
      pointer = place
      isMove
    }
  }

  /** The user is about to do something in the document that the page has to answer, or has done it. */
  private def touch(): Unit = {
    isTouched = true
    if (isParked) if (wakes == RemoteWord.Never) refuse(RemoteWord.Busy) else wake()
  }

  /** The browser shows the page again. */
  private def comeBack(): Unit = if (!isParked || served == null || wakes == RemoteWord.OnSign) wake()

  /** The server takes no other page now. What is shown can be read on, and whoever wants more hears why there is no more. */
  private def refuse(reason: String): Unit = {
    hangUp()
    isParked = true
    refusedAt = js.Date.now()
    state("parked")
    if (served != null) served.nn.forget()
    if (isTouched) notice.show(text(reason), null, FailureShown)
    isTouched = false
  }

  private def take(next: Start): Unit = {
    start = next
    texts = next.texts
    alive = next.alive
    every = next.every
    asked = js.Date.now()
  }

  private def connect(): Unit = if (!isOver && socket == null) {
    stopWaiting()
    if (start == null) ask()
    else {
      val next = new dom.WebSocket(webSocket(start.nn.socket))
      socket = next
      isOpen = false
      next.onopen = _ => if (socket eq next) {
        isOpen = true
        greet()
      }
      next.onmessage = event => {
        val text = event.data.asInstanceOf[String]
        delayed(if (socket eq next) hear(text))
      }
      next.onclose = event => if (socket eq next) lose(event.code)
      silence = later(AnswerWithin)(drop())
    }
  }

  /** Asks for another ticket. Whoever is not signed in any more hears of it here: a WebSocket that is refused does not say
    * why.
    */
  private def ask(): Unit = {
    val abort   = new dom.AbortController
    val request = js.Dynamic.literal(cache = "no-store", credentials = "same-origin", redirect = "manual", signal = abort.signal)
    val timer   = later(AnswerWithin)(abort.abort())
    val fail: js.Function1[Any, Any] = _ => { dom.window.clearTimeout(timer); tryLater() }
    val go: js.Function1[Start, Any] = next => { dom.window.clearTimeout(timer); take(next); connect() }
    val look: js.Function1[js.Dynamic, Any] = response => {
      val status = response.status.asInstanceOf[Int]
      val kind   = response.headers.get("Content-Type").asInstanceOf[String | Null]
      if (status == 200 && kind != null && kind.startsWith("application/json")) response.json().`then`(go, fail)
      else {
        dom.window.clearTimeout(timer)
        // A login page in the way answers with its address, or with itself.
        val isLogin = status == 401 || status == 403 || status == 200 || response.`type`.asInstanceOf[Any] == "opaqueredirect"
        if (isLogin) end(RemoteWord.Login) else tryLater()
      }
    }
    val _ = js.Dynamic.global.fetch(again, request).`then`(look, fail)
  }

  private def greet(): Unit = {
    val window = dom.window
    val zone   = js.Dynamic.global.Intl.DateTimeFormat().resolvedOptions().timeZone.asInstanceOf[Any]
    val lang   = dom.document.documentElement.asInstanceOf[js.Dynamic].lang.asInstanceOf[String]
    // One after the other: a list from its elements brings a good part of the collections along.
    var values = ("window", window.innerWidth.toInt.toString + "x" + window.innerHeight.toInt) :: Nil
    values ::= ("zone", if (js.isUndefined(zone)) "" else zone.toString)
    values ::= ("language", if (served != null) served.nn.language else if (lang.isEmpty) window.navigator.language else lang)
    values ::= ("address", around.address)
    values ::= ("ticket", start.nn.ticket)
    values ::= ("version", Version)
    if (dom.document.hidden) values ::= ("hidden", "yes")
    if (left.nonEmpty) values ::= ("state", left)
    if (served != null && before == null) values ::= ("served", served.nn.length.toString)
    if (page.nonEmpty) {
      values ::= ("applied", view.applied.toString)
      values ::= ("page", page)
    }
    say(new RemoteWord(RemoteWord.Hello, values).text)
  }

  private def say(message: String): Unit = if (!isOver) {
    // The server would end the page for it, and the user would see that later.
    if (start != null && message.length > start.nn.most) end(RemoteWord.Large)
    else {
      val to = socket
      delayed(if (to != null && (to eq socket) && isOpen) send(to, message))
      // Somebody who does not answer may be gone, and the network does not say so.
      if (silence == 0) silence = later(ProbeAfter)(probe())
    }
  }

  /** Sends a message, a long one in parts: each is answered, so that a slow network is not taken for a dead one. */
  private def send(to: dom.WebSocket, message: String): Unit =
    if (message.length <= RemoteWord.PartLength) to.send(message)
    else {
      var from = 0
      while (from < message.length) {
        var until = math.min(from + RemoteWord.PartLength, message.length)
        // The two halves of a character stay together.
        if (until < message.length && Character.isHighSurrogate(message.charAt(until - 1))) until -= 1
        to.send((if (until < message.length) RemoteWord.Part else RemoteWord.LastPart) + message.substring(from, until))
        from = until
      }
    }

  private def delayed(task: => Unit): Unit = {
    val latency = if (start == null) 0 else start.nn.latency
    if (latency == 0) task else { val _ = later(latency / 2.0)(task) }
  }

  /** Asks whether the server is still there. */
  private def probe(): Unit = if (socket != null && isOpen) {
    dom.window.clearTimeout(silence)
    silence = later(AnswerWithin)(drop())
    delayed(if (socket != null && isOpen) socket.nn.send(RemoteWord.Ping))
  }

  /** Something has changed: the network is back, or the user is. */
  private def wake(): Unit = if (!isOver) {
    if (socket == null) {
      failures = 0
      if (isParked) state("connecting")
      isParked = false
      isWoken = true
      connect()
    } else if (isWelcome) probe()
  }

  /** Gives up this connection without waiting for the end of it, which a dead network never tells. */
  private def drop(): Unit = lose(0)

  private def lose(code: Int): Unit = {
    hangUp()
    if (code == PolicyViolated) end(RemoteWord.Login)
    else {
      // One that never opened may have been refused, for a reason that only another start tells.
      if (!isOpen) start = null
      tryLater()
    }
  }

  private def hangUp(): Unit = {
    val old = socket
    socket = null
    isWelcome = false
    stopWaiting()
    view.disconnect()
    if (old != null) old.close()
  }

  private def tryLater(): Unit = if (!isOver) {
    if (telling == 0) telling = later(TellAfter) {
      state("lost")
      view.suspend()
      if (served != null) served.nn.suspend()
      notice.show(text("lost"), null)
    }
    // At once, and then less and less often; not all browsers of a server that comes back at the same moment.
    val pause = if (failures == 0) 0 else math.min(RetryAtMost, 250.0 * (1 << math.min(failures, 10)))
    failures += 1
    stopWaiting()
    retry = later(pause * (0.5 + js.Math.random() / 2))(connect())
  }

  // --- what the server says ---------------------------------------------------------------------------------------------

  private def hear(message: String): Unit = {
    dom.window.clearTimeout(silence)
    silence = 0
    if (RemoteWord.isPage(message)) show(message)
    else {
      val word = RemoteWord.parse(message)
      word.word match {
        case RemoteWord.Welcome => goOn(word("page"), word("lost"))
        case RemoteWord.State   =>
          keep(word("data"))
          view.keep(isAll = word("lost").isEmpty)
        case RemoteWord.Left    => notice.show(text("openEntries"), null, EntriesShown)
        case RemoteWord.Failed  => notice.show(text("failed"), null, FailureShown)
        case RemoteWord.Goodbye => part(word("reason"))
        case _                  => ()
      }
    }
  }

  private def goOn(name: String, lost: String): Unit = {
    if (name != page) {
      if (page.nonEmpty) renew(lost == RemoteWord.AllOfIt)
      // What was too much to be kept is still here, if the page is.
      isLost = lost == RemoteWord.AllOfIt || lost.nonEmpty && page.isEmpty
      openedAt = js.Date.now()
    }
    page = name
    isWoken = false
    isTouched = false
    failures = 0
    dom.window.clearTimeout(telling)
    telling = 0
    isWelcome = true
    if (served != null) {
      served.nn.resume()
      notice.hide()
      state("connecting")
    } else if (before == null) stand()
    view.connect(say)
  }

  /** The user can use the page. */
  private def stand(): Unit = {
    notice.hide()
    state("connected")
    if (isLost) notice.show(text("lostEntries"), null, EntriesShown)
    isLost = false
  }

  /** What the browser has to have for the page that follows this one, also if the document is loaded again. */
  private def keep(state: String): Unit = {
    left = state
    try if (state.isEmpty) dom.window.sessionStorage.removeItem(storage) else dom.window.sessionStorage.setItem(storage, state)
    catch { case _: Throwable => () } // a browser may not allow it
  }

  // --- a page that is built again ---------------------------------------------------------------------------------------

  /** The server has built the page again: it comes into another place, which is not shown yet. */
  private def renew(isLost: Boolean): Unit = {
    setAside()
    if (isLost) before.nn.view.keepNothing()
  }

  private def setAside(): Unit = {
    if (before == null) before = new Shown(place, view) else drop(new Shown(place, view))
    handover = null
    before.nn.view.suspend()
    place = host.insertBefore(dom.document.createElement("div"), before.nn.place).asInstanceOf[dom.Element]
    show(place, "none")
    view = new LivePageView(place, around)
  }

  // Not as an attribute, which a content security policy refuses.
  private def show(place: dom.Element, display: String): Unit = place.asInstanceOf[dom.HTMLElement].style.display = display

  private def drop(shown: Shown): Unit = {
    shown.view.close()
    val _ = host.removeChild(shown.place)
  }

  /** The page has changed. */
  private def settle(): Unit =
    if (before != null) {
      val next = before.nn.view.handOver()
      if (next.fits(place)) swap(next)
      else if (swapping == 0) swapping = later(SwapWithin)(if (before != null) swap(before.nn.view.handOver()))
    } else if (handover != null) give()

  private def swap(next: Handover): Unit = {
    dom.window.clearTimeout(swapping)
    swapping = 0
    val document = served
    val entered  = if (document == null) null else document.entered
    show(place, "")
    drop(before.nn)
    before = null
    served = null
    handover = next
    handoverUntil = js.Date.now() + GivenWithin
    if (isWelcome) stand()
    if (document == null) give() else document.give(place, entered.nn, uploads)(give())
  }

  private def give(): Unit = {
    if (js.Date.now() > handoverUntil) handover.nn.forget()
    if (handover.nn.give(place)) handover = null
  }

  private def show(batch: String): Unit =
    try {
      if (served != null && before == null) adopt(batch) else view.receive(batch)
      settle()
    } catch {
      case error: Throwable =>
        dom.console.error("A batch of the page's could not be shown.", error.asInstanceOf[js.Any])
        end(RemoteWord.Broken)
    }

  /** The page's first batch. It takes the document over, or has too little for that yet: then it goes on beside it, as a page
    * that is built again.
    */
  private def adopt(batch: String): Unit = {
    val document = served.nn
    val entered  = document.entered
    val adoption = new Adoption(place, batch, entered)
    if (adoption.fits(document.length)) {
      adoption.play(view)
      served = null
      stand()
      document.give(place, entered, uploads)(())
    } else {
      view.disconnect()
      setAside()
      view.connect(say)
      view.receive(batch)
    }
  }

  private def part(reason: String): Unit = reason match {
    case RemoteWord.Ticket =>
      start = null
      hangUp()
      tryLater()
    case RemoteWord.Stop   => drop()
    case RemoteWord.Parked =>
      hangUp()
      view.suspend()
      isParked = true
      state("parked")
    case RemoteWord.Busy | RemoteWord.Limit if served != null || isWoken => refuse(reason)
    case other                                                           => end(other)
  }

  /** The end of the page here: what it shows stays, to be read and copied, and does nothing any more. */
  private def end(reason: String): Unit = {
    isOver = true
    hangUp()
    dom.window.clearTimeout(telling)
    dom.window.clearTimeout(swapping)
    // A page that cannot be shown with what was kept has to be there without it the next time.
    if (reason == RemoteWord.Broken && js.Date.now() - openedAt < BrokenWithin) keep("")
    if (before != null) {
      drop(new Shown(place, view))
      place = before.nn.place
      view = before.nn.view
      before = null
    }
    view.suspend()
    if (served != null) served.nn.suspend()
    state("over")
    host.setAttribute("data-remote-reason", reason)
    val about = reason match {
      case RemoteWord.Login | RemoteWord.Limit | RemoteWord.Busy | RemoteWord.Large | RemoteWord.Broken => reason
      case RemoteWord.Protocol                                                        => "broken"
      case _                                                                          => "gone"
    }
    notice.show(text(about), text("reload"))
  }

  private def text(name: String): String = {
    val text = texts.asInstanceOf[js.Dynamic].selectDynamic(name).asInstanceOf[Any]
    if (js.isUndefined(text)) "" else text.asInstanceOf[String]
  }

  // --- the session ------------------------------------------------------------------------------------------------------

  /** The user does something. The HTTP session does not hear of it over the WebSocket, and would end in the middle of a
    * long text: every now and then a request says so. Whoever does nothing makes none, and is signed out as elsewhere.
    */
  private def use(): Unit = if (every > 0 && asking == 0 && !isOver)
    asking = later(math.max(0.0, asked + every - js.Date.now())) {
      asking = 0
      asked = js.Date.now()
      val nothing: js.Function1[Any, Any] = _ => ()
      val _ = js.Dynamic.global.fetch(alive, js.Dynamic.literal(cache = "no-store", credentials = "same-origin", redirect = "manual"))
        .`then`(nothing, nothing)
    }

  // --- leaving ----------------------------------------------------------------------------------------------------------

  /** The user goes to another page. A browser that keeps this one for the way back does so only without a connection. */
  private def leave(isKept: Boolean): Unit = if (!isOver) {
    if (!isKept && isWelcome) socket.nn.send(RemoteWord.Bye)
    hangUp()
  }

  /** Leaves the page for good. */
  def close(): Unit = {
    leave(isKept = false)
    isOver = true
    dom.window.clearTimeout(telling)
    dom.window.clearTimeout(asking)
    dom.window.clearTimeout(swapping)
    dom.window.clearInterval(ticking)
    if (before != null) before.nn.view.close()
    if (served != null) served.nn.close()
    listeners.close()
    uploads.close()
    around.close()
    view.close()
    notice.hide()
  }
}

object RemoteClient {

  /** Opens the page whose start is `json` for a window that it has to itself: its address is the one in the address line,
    * and the history is the page's.
    */
  def open(host: dom.Element, json: String): RemoteClient = {
    val start  = js.JSON.parse(json).asInstanceOf[Start]
    val client = new RemoteClient(host, start.again, new WindowPlace(start.title, start.attributes, start.language), start)
    client.begin(start)
    client
  }

  /** Opens a page of the application whose start is at the address `start`, `/_remote/app/start` for one. `address` is
    * the page's address in the application, empty for its first page. The window's own stays as it is.
    */
  def ask(host: dom.Element, start: String, address: String = ""): RemoteClient = ask(host, start, new Place(address))

  private[client] def ask(host: dom.Element, start: String, around: Place): RemoteClient = {
    val client = new RemoteClient(host, start, around, null)
    client.begin(null)
    client
  }

  /** The address of a WebSocket at this path of the document's server. */
  private def webSocket(path: String): String = {
    val location = dom.window.location
    (if (location.protocol == "https:") "wss://" else "ws://") + location.host + path
  }

  /** Where a page is shown, and by whom. */
  private final class Shown(val place: dom.Element, val view: LivePageView)

  private def stored(storage: String): String =
    try {
      val text = dom.window.sessionStorage.getItem(storage)
      if (text == null) "" else text
    } catch { case _: Throwable => "" }

  private[client] trait Start extends js.Object {
    val socket: String
    val again: String
    val alive: String
    val every: Int
    val styles: String
    val ticket: String
    val latency: Int
    val most: Int
    val texts: js.Object

    // With a document only: what it shows, and what in it is the page's.
    val language: String
    val length: Int
    val title: js.UndefOr[String]
    val attributes: js.UndefOr[String]
    val wake: js.UndefOr[String] // when the page comes alive, if that is not at once; then there is no ticket
  }

  private val Version = s"${RemoteVersion.Connection}.${LivePageView.Version}"

  // In milliseconds.
  private final val PingEvery    = 25000
  private final val AnswerWithin = 10000
  private final val ProbeAfter   = 5000
  private final val TellAfter    = 1000
  private final val RetryAtMost  = 10000.0
  private final val FailureShown = 8000
  private final val EntriesShown = 20000

  /** After the server has taken no other page a mere sign of the user does not ask again for so long. */
  private final val RefusedFor = 15000.0

  /** How long the new display may take until everything has its place in it. */
  private final val SwapWithin  = 700.0
  private final val GivenWithin = 5000.0

  private final val BrokenWithin = 10000.0

  /** The code of a WebSocket that the server closes because its HTTP session has ended. */
  private final val PolicyViolated = 1008
}
