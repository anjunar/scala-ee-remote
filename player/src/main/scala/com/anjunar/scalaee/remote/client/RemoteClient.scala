package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.remote.internal.{RemoteVersion, RemoteWord}
import com.anjunar.scalaee.ui.remote.LivePageView
import org.scalajs.dom

import scala.scalajs.js

/** A browser window's connection to a page on the server (docs/ARCHITECTURE.md 6): it opens the page in `host`, goes on
  * after an interruption where it was, and says so when it cannot.
  *
  * `start` is what a document of the server's brought along, as JSON, or the address that gives it.
  *
  * On `host` the attribute `data-remote-state` says how it stands: `connecting`, `connected`, `lost` while it tries to
  * come back, `over` when it does not try any more.
  */
final class RemoteClient private (host: dom.Element, again: String, around: Place) {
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

  private val place  = host.appendChild(dom.document.createElement("div")).asInstanceOf[dom.Element]
  private val notice = new Notice(host)
  private val view   = new LivePageView(place, around)

  around.moved = address => if (isOver) around.leave() else view.moved(address)

  private var closing = List.empty[() => Unit]
  listen(dom.window, "online")(_ => wake())
  listen(dom.window, "offline")(_ => wake())
  listen(dom.document, "visibilitychange")(_ => if (!dom.document.hidden) wake())
  listen(dom.window, "pagehide")(event => leave(event.asInstanceOf[js.Dynamic].persisted.asInstanceOf[Boolean]))
  listen(dom.window, "pageshow")(event => if (event.asInstanceOf[js.Dynamic].persisted.asInstanceOf[Boolean]) wake())
  "pointerdown keydown input".split(" ").foreach(event => listen(host, event)(_ => use()))
  private val ticking = dom.window.setInterval(() => if (isWelcome) probe(), PingEvery)

  private def listen(target: dom.EventTarget, name: String)(handler: dom.Event => Unit): Unit = {
    val listener: js.Function1[dom.Event, Unit] = event => handler(event)
    target.addEventListener(name, listener, true)
    closing ::= (() => target.removeEventListener(name, listener, true))
  }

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
    state("connecting")
    if (first != null) take(first)
    connect()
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
    values ::= ("language", if (lang.isEmpty) window.navigator.language else lang)
    values ::= ("address", around.address)
    values ::= ("ticket", start.nn.ticket)
    values ::= ("version", Version)
    if (page.nonEmpty) {
      values ::= ("applied", view.applied.toString)
      values ::= ("page", page)
    }
    say(new RemoteWord(RemoteWord.Hello, values).text)
  }

  private def say(message: String): Unit = {
    val to = socket
    delayed(if (to != null && (to eq socket) && isOpen) to.send(message))
    // Somebody who does not answer may be gone, and the network does not say so.
    if (silence == 0) silence = later(ProbeAfter)(probe())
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
        case RemoteWord.Welcome => goOn(word("page"))
        case RemoteWord.Failed  => notice.show(text("failed"), null, FailureShown)
        case RemoteWord.Goodbye => part(word("reason"))
        case _                  => ()
      }
    }
  }

  private def goOn(name: String): Unit = {
    page = name
    failures = 0
    dom.window.clearTimeout(telling)
    telling = 0
    isWelcome = true
    notice.hide()
    state("connected")
    view.connect(say)
  }

  private def show(batch: String): Unit =
    try view.receive(batch)
    catch {
      case error: Throwable =>
        dom.console.error("A batch of the page's could not be shown.", error.asInstanceOf[js.Any])
        end(RemoteWord.Broken)
    }

  private def part(reason: String): Unit = reason match {
    case RemoteWord.Ticket =>
      start = null
      hangUp()
      tryLater()
    case RemoteWord.Stop => drop()
    case other           => end(other)
  }

  /** The end of the page here: what it shows stays, to be read and copied, and does nothing any more. */
  private def end(reason: String): Unit = {
    isOver = true
    hangUp()
    dom.window.clearTimeout(telling)
    view.suspend()
    state("over")
    host.setAttribute("data-remote-reason", reason)
    val about = reason match {
      case RemoteWord.Login | RemoteWord.Limit | RemoteWord.Broken => reason
      case RemoteWord.Protocol                                     => "broken"
      case _                                                       => "gone"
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
    dom.window.clearInterval(ticking)
    closing.foreach(_())
    closing = Nil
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
    val client = new RemoteClient(host, start.again, new WindowPlace)
    client.begin(start)
    client
  }

  /** Opens a page of the application whose start is at the address `start`, `/_remote/app/start` for one. `address` is
    * the page's address in the application, empty for its first page. The window's own stays as it is.
    */
  def ask(host: dom.Element, start: String, address: String = ""): RemoteClient = ask(host, start, new Place(address))

  private[client] def ask(host: dom.Element, start: String, around: Place): RemoteClient = {
    val client = new RemoteClient(host, start, around)
    client.begin(null)
    client
  }

  /** The address of a WebSocket at this path of the document's server. */
  private def webSocket(path: String): String = {
    val location = dom.window.location
    (if (location.protocol == "https:") "wss://" else "ws://") + location.host + path
  }

  private trait Start extends js.Object {
    val socket: String
    val again: String
    val alive: String
    val every: Int
    val styles: String
    val ticket: String
    val latency: Int
    val texts: js.Object
  }

  private val Version = s"${RemoteVersion.Connection}.${LivePageView.Version}"

  // In milliseconds.
  private final val PingEvery    = 25000
  private final val AnswerWithin = 10000
  private final val ProbeAfter   = 5000
  private final val TellAfter    = 1000
  private final val RetryAtMost  = 10000.0
  private final val FailureShown = 8000

  /** The code of a WebSocket that the server closes because its HTTP session has ended. */
  private final val PolicyViolated = 1008
}
