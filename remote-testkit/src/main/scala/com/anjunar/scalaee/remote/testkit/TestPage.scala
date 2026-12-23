package com.anjunar.scalaee.remote.testkit

import com.anjunar.scalaee.http.testing.{TestRequest, TestResponse}
import com.anjunar.scalaee.remote.internal.{PageFiles, RemoteHandshake, RemoteLine, RemoteWord}
import com.anjunar.scalaee.ui.browser.HostElement
import com.anjunar.scalaee.ui.html.HeadEntry
import com.anjunar.scalaee.ui.remote.{LivePage, PageFrame}
import com.anjunar.scalaee.ui.remote.testkit.{Screen, ScreenElement, ScreenException}
import com.anjunar.scalaee.websocket.{CloseReason, Session}

import java.net.{URLDecoder, URLEncoder}
import java.util.concurrent.{LinkedBlockingQueue, TimeUnit}
import scala.collection.mutable
import scala.concurrent.Future
import scala.concurrent.duration.*

/** A page that is open in a browser of a test's. The test looks at what it shows and does what its user does:
  *
  * {{{
  * page.field("Name").enter("Ada")
  * page.button("Save").click()
  * page.await(page.text.contains("Saved"))
  * }}}
  *
  * What the user does has been heard and answered by the page when the call returns, with what a handler has left for
  * `Remote.later`. What comes after that, the answer of a service for one, is what [[await]] is for. If something fails in the page meanwhile, the call throws it, unless it is in
  * [[failing]].
  *
  * One thread uses a page.
  *
  * @param document
  *   what the server has answered for the page's address, before the page: its status, its headers and its HTML, as a
  *   search engine gets them. A page that is shown within another has none ([[TestBrowser.openView]]).
  */
final class TestPage private[testkit] (browser: TestBrowser, application: String, opened: String, endsSite: Boolean, val document: Option[TestResponse]) {
  import TestPage.*

  private val pages                       = browser.site.pages(application)
  private val come                        = new LinkedBlockingQueue[String]
  private var line: Wire | Null           = null
  private var name                        = "" // the server's name of the page
  private var kept                        = "" // what the browser keeps of the page for the next one
  private var over: Option[String]        = None
  private var entries                     = Vector(opened) // the browser's history, and where it is
  private var entry                       = 0
  private var head: List[HeadEntry]       = Nil
  private val files                       = mutable.ArrayBuffer.empty[TestFile]
  private var shown: Screen               = newScreen()

  /** How long the page may take to answer. */
  var patience: FiniteDuration = 10.seconds

  // --- what it shows ----------------------------------------------------------------------------------------------------

  /** The window that shows the page. It is another one after [[resume]]. */
  def screen: Screen = shown

  def text: String                                      = shown.text
  def html: String                                      = shown.html
  def all(selector: String): Seq[ScreenElement]         = shown.all(selector)
  def one(selector: String): ScreenElement              = shown.one(selector)
  def one(selector: String, text: String): ScreenElement = shown.one(selector, text)
  def exists(selector: String): Boolean                 = shown.exists(selector)
  def button(name: String): ScreenElement               = shown.button(name)
  def link(name: String): ScreenElement                 = shown.link(name)
  def field(label: String): ScreenElement               = shown.field(label)

  /** The address in the browser's address line. */
  def address: String = { look(); entries(entry) }

  /** The document's title, as far as the page has set one. */
  def title: String = { look(); head.find(_.tagName == "title").flatMap(_.text).getOrElse("") }

  /** What the page has put in the head of the document. */
  def headEntries: Seq[HeadEntry] = { look(); head }

  /** The files that the page has given to its user since the last call. */
  def takeFiles(): Seq[TestFile] = {
    look()
    val taken = files.toSeq
    files.clear()
    taken
  }

  /** Why the page has ended, if it has: `login` when nobody is signed in any more, `limit`, `broken`, and the others of
    * docs/ARCHITECTURE.md 5.5; `left` if the user has followed a link out of the application, and `closed`.
    */
  def ending: Option[String] = { look(); over }

  // --- time -------------------------------------------------------------------------------------------------------------

  /** Waits until this is so, and fails when it is not in time. */
  def await(isSo: => Boolean, within: FiniteDuration = patience): Unit = {
    val until = System.nanoTime + within.toNanos
    look()
    while (!isSo) {
      if (System.nanoTime > until) throw new AssertionError(s"It has not come true within $within. The page reads: ${text.take(2000)}")
      take(20)
      check()
    }
  }

  /** Does something in which the page is to fail, and answers what has failed. */
  def failing(does: => Unit): Throwable = {
    val failures = browser.site.failures
    val until    = System.nanoTime + patience.toNanos
    isExpected = true
    try {
      does
      while (failures.isEmpty && System.nanoTime < until) take(20)
    } finally isExpected = false
    if (failures.isEmpty) throw new AssertionError("Nothing has failed in the page.")
    val first = failures.poll()
    failures.clear()
    first
  }
  private var isExpected = false

  // --- the browser around it --------------------------------------------------------------------------------------------

  /** The browser goes back to the address before, if that is one of the page's. */
  def back(): Unit = {
    look()
    if (entry == 0) throw new ScreenException("There is no address to go back to.")
    go(entry - 1)
  }

  def forward(): Unit = {
    look()
    if (entry == entries.size - 1) throw new ScreenException("There is no address to go forward to.")
    go(entry + 1)
  }

  private def go(to: Int): Unit = {
    entry = to
    shown.moved(entries(to))
  }

  /** The user chooses these files in a field of the page's `FileUpload`. */
  def attach(field: ScreenElement, files: TestFile*): Unit = {
    val to = field.attribute("data-remote-upload").getOrElse(throw new ScreenException(s"Nobody can give a file to $field: it is no FileUpload."))
    if (field.isDisabled) throw new ScreenException(s"Nobody can give a file to $field: it is disabled.")
    files.foreach { file =>
      val headers = Seq(
        "Host" -> "localhost", "Content-Type" -> file.contentType, "Content-Length" -> file.content.length.toString,
        PageFiles.NameHeader -> URLEncoder.encode(file.name, "UTF-8").replace("+", "%20"), PageFiles.SizeHeader -> file.content.length.toString
      )
      val most     = field.attribute("data-remote-most").flatMap(_.toLongOption).getOrElse(Long.MaxValue)
      val content  = if (file.content.length > most) Array.emptyByteArray else file.content
      val sent     = if (content.length == file.content.length) headers else headers.filterNot(_._1 == "Content-Length") :+ ("Content-Length" -> "0")
      val response = browser.client.send(TestRequest("POST", to, sent, content))
      if (response.status != 204) throw new AssertionError(s"The server answers ${response.status} to the file $file.")
    }
    // What the page does with them is a turn of its own, after what the requests have said to it.
    settle()
  }

  /** The connection breaks. The page goes on, and what the user does waits for [[reconnect]]. */
  def disconnect(): Unit = {
    look()
    shown.disconnect()
    line.nn.drop()
    line = null
  }

  /** The browser is back, and goes on where it was. */
  def reconnect(): Unit = {
    if (line != null) disconnect()
    greet(browser.start(application))
  }

  /** The server ends the page, as it does with one that nobody has looked at for long, and builds it again of what the
    * browser has kept. It is the same after a restart or a release of the server. What `remembered` and the forms have to
    * keep is there again, and nothing else.
    */
  def resume(): Unit = {
    look()
    val page = pages.find(name, line.nn.caller.owner).getOrElse(throw new AssertionError("The server does not have the page any more."))
    page.park()
    waitFor(over.nonEmpty)
    if (!over.contains(RemoteWord.Parked)) throw new AssertionError(s"The page has ended: ${over.get}")
    over = None
    shown.close()
    shown = newScreen()
    greet(browser.start(application))
    settle()
  }

  /** Closes the window. */
  def close(): Unit = {
    if (over.isEmpty && line != null) line.nn.say(RemoteWord.Bye)
    end("closed")
    if (endsSite) browser.site.stop()
  }

  // --- the connection ---------------------------------------------------------------------------------------------------

  private def newScreen(): Screen = new Screen(
    new Screen.Line {
      def look(): Unit     = TestPage.this.look()
      def answered(): Unit = TestPage.this.answered()
    },
    new Frame
  )

  private[testkit] def begin(start: String): Unit = {
    greet(start)
    // The first batch, and what the page asks the browser for with it.
    waitFor(shown.applied > 0 || over.nonEmpty)
    over.foreach(reason => throw new AssertionError(s"The page does not open: $reason", browser.site.failures.poll()))
    answered()
  }

  private def greet(start: String): Unit = {
    val made = new Wire(Wire.connect(browser, TestBrowser.value(start, "socket")), come)
    line = made
    val before = name
    val hello  = Seq(
      "version" -> RemoteLine.Version, "ticket" -> TestBrowser.value(start, "ticket"), "address" -> entries(entry), "language" -> browser.language,
      "zone" -> browser.timeZone, "window" -> s"${browser.width}x${browser.height}"
    ) ++ (if (before.isEmpty) Nil else Seq("page" -> before, "applied" -> shown.applied.toString)) ++ (if (kept.isEmpty) Nil else Seq("state" -> kept))
    name = ""
    made.say(RemoteWord(RemoteWord.Hello, hello*).text)
    waitFor(name.nonEmpty || over.nonEmpty)
    if (over.isEmpty) {
      if (before.nonEmpty && name != before && shown.applied > 0) {
        shown.close()
        shown = newScreen()
      }
      shown.connect(made.say)
    }
  }

  private def look(): Unit = {
    var message = come.poll()
    while (message != null) {
      hear(message)
      message = come.poll()
    }
    check()
  }

  private def answered(): Unit = {
    if (over.nonEmpty) throw new ScreenException(s"The page has ended: ${over.get}")
    if (line != null) waitFor(shown.isAnswered || over.nonEmpty)
    if (line != null) settle()
    check()
    follow()
  }

  /** Until the page has done what waits for it now. */
  private def settle(): Unit = {
    val page = pages.find(name, line.nn.caller.owner)
    page.foreach(_.settled())
    look()
  }

  private def waitFor(isSo: => Boolean): Unit = {
    val until = System.nanoTime + patience.toNanos
    while (!isSo) {
      if (System.nanoTime > until) throw new AssertionError(s"The page has not answered within $patience.")
      take(200)
    }
  }

  private def take(millis: Long): Unit = {
    val message = come.poll(millis, TimeUnit.MILLISECONDS)
    if (message != null) hear(message)
  }

  private def check(): Unit = if (!isExpected) {
    val failure = browser.site.failures.poll()
    if (failure != null) throw new AssertionError(s"Something has failed in the page: $failure", failure)
  }

  private def hear(message: String): Unit =
    if (RemoteWord.isPage(message)) { if (over.isEmpty) shown.receive(message) }
    else {
      val word = RemoteWord.parse(message)
      word.word match {
        case RemoteWord.Welcome => name = word("page")
        case RemoteWord.State   => kept = word("data")
        case RemoteWord.Goodbye => end(word("reason"))
        case _                  => ()
      }
    }

  private def end(reason: String): Unit = if (over.isEmpty) {
    over = Some(reason)
    line = null
    shown.disconnect()
  }

  /** The browser goes where the user has clicked, away from the page. */
  private def follow(): Unit = shown.takeFollowed().map(LivePage.written).foreach { address =>
    if (line != null) line.nn.say(RemoteWord.Bye)
    entries = entries.take(entry + 1) :+ address
    entry += 1
    end("left")
  }

  /** What is around the page: the address line, the head of the document, and what the browser loads. */
  private final class Frame extends PageFrame {
    def navigate(address: String, replaces: Boolean): Unit =
      if (replaces) entries = entries.updated(entry, address)
      else {
        entries = entries.take(entry + 1) :+ address
        entry += 1
      }

    def back(address: String): Unit = {
      if (entry > 0 && PageFrame.isPage(entries(entry - 1), address)) entry -= 1
      else entries = entries.updated(entry, address)
      isMoving = true
    }
    private var isMoving = false

    def shown(isThere: Boolean): Unit = if (isMoving) {
      isMoving = false
      screen.moved(entries(entry))
    }

    def scrollTo(element: HostElement | Null): Unit                                   = ()
    def describe(entries: List[HeadEntry], attributes: List[(String, String)]): Unit = head = entries

    def download(address: String): Unit = {
      val response = browser.get(address)
      // One that cannot be written the page says itself.
      if (response.status != 200 && response.status != 500) throw new AssertionError(s"The server answers ${response.status} for a file of the page's.")
      if (response.status == 200) keep(response)
    }

    private def keep(response: TestResponse): Unit = {
      val named = response.header("Content-Disposition").flatMap(value => """filename\*=UTF-8''([^;]*)""".r.findFirstMatchIn(value))
      files += new TestFile(named.fold("")(found => URLDecoder.decode(found.group(1).nn.replace("+", "%2B"), "UTF-8")), response.header("Content-Type").getOrElse(""), response.bytes)
    }
  }
}

private object TestPage {

  /** A connection without a network: the server's end of it is the one that a WebSocket has. */
  final class Wire(val caller: RemoteHandshake.Caller, come: LinkedBlockingQueue[String]) extends Session {
    private val line               = new RemoteLine(this, caller)
    @volatile private var isGone   = false
    val id: String                 = "test"
    val requestUri: String         = caller.arrival.origin
    val queryString: Option[String]             = None
    val pathParameters: Map[String, String]     = Map.empty
    val userProperties: mutable.Map[String, Any] = mutable.Map.empty

    def isOpen: Boolean                       = !isGone
    def sendText(text: String): Future[Unit]  = { if (!isGone) come.add(text); Future.unit }
    def close(): Unit                         = close(null.asInstanceOf[CloseReason])
    def close(reason: CloseReason): Unit      = if (!isGone) {
      isGone = true
      // The page that ends has still its turn.
      val _ = Thread.ofVirtual().start(() => line.closed())
    }

    def say(message: String): Unit = if (!isGone) line.received(message)
    def drop(): Unit               = { isGone = true; line.closed() }
  }

  object Wire {

    /** Goes the way of a handshake through the deployment's filters, and gets who calls. */
    def connect(browser: TestBrowser, socket: String): RemoteHandshake.Caller = {
      var caller: RemoteHandshake.Caller | Null = null
      RemoteHandshake.taker.set(found => caller = found)
      val response =
        try browser.get(socket, "Connection" -> "Upgrade", "Upgrade" -> "websocket")
        finally RemoteHandshake.taker.remove()
      if (caller == null) throw new AssertionError(s"The server takes no connection of the page's: it answers ${response.status}.")
      caller.nn
    }
  }
}
