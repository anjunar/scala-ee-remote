package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.json.Json
import com.anjunar.scalaee.remote.internal.RemoteLine

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse, WebSocket}
import java.util.concurrent.{CompletionStage, CountDownLatch, Executors, LinkedBlockingQueue, Semaphore, ThreadLocalRandom, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable
import scala.language.unsafeNulls

/** Many users at once, against a [[TestServer]] in a process of its own (docs/ARCHITECTURE.md 8.4; `load/run.ps1` starts
  * both). Each works in a [[TestOffice]] as a person does, over a WebSocket and by the protocol, without a browser that
  * shows it.
  *
  *   - `work <users> <seconds> [<think>]`: how long an event takes until its answer is there, while so many work at once;
  *     `think` is what a second of a person's lasts, 0 for one who never thinks
  *   - `flood <users> <seconds>`: the same, while one browser says as much as it can
  *   - `churn <pages> <at once>`: pages that open, are used and close, and what is left of them
  *   - `back <users>`: all lose their connection in one moment and come back
  */
object LoadRun {

  def main(args: Array[String]): Unit = {
    val run = new LoadRun(args(0))
    args(1) match {
      case "work"  => run.work(args(2).toInt, args(3).toInt, args.lift(4).fold(1.0)(_.toDouble), floods = false)
      case "flood" => run.work(args(2).toInt, args(3).toInt, 1.0, floods = true)
      case "churn" => run.churn(args(2).toInt, args(3).toInt)
      case "back"  => run.back(args(2).toInt)
    }
    System.exit(0)
  }
}

final class LoadRun(server: String) {

  private val client = HttpClient.newBuilder.executor(Executors.newVirtualThreadPerTaskExecutor()).build()

  private def get(path: String): String =
    client.send(HttpRequest.newBuilder(URI.create(s"http://$server$path")).build(), HttpResponse.BodyHandlers.ofString()).body

  /** The server's bytes in use, its processor time in milliseconds, its time for collections and its threads. */
  private def measured(): Array[Long] = get("/heap").split(' ').map(_.toLong)

  private def say(line: String): Unit = System.out.println(line)

  // --- a user -----------------------------------------------------------------------------------------------------------

  private final class User(think: Double) {
    private var received = new LinkedBlockingQueue[String] // of the connection that there is
    private val elements = mutable.LinkedHashMap.empty[String, (Int, String, Int)] // by id: the node, its event, the rule
    private val sending  = new Semaphore(1)
    private var web: WebSocket | Null = null
    private var number   = 0
    private var applied  = 0
    private var edits    = 0
    private var unsaid   = 0 // characters since the last word
    var page             = ""
    var bytes            = 0L
    val times            = mutable.ArrayBuffer.empty[Int] // in microseconds

    private final class Heard(received: LinkedBlockingQueue[String]) extends WebSocket.Listener {
      private val text = new java.lang.StringBuilder
      override def onText(socket: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] = {
        text.append(data)
        if (last) { received.add(text.toString); text.setLength(0) }
        socket.request(1)
        null
      }
      override def onClose(socket: WebSocket, code: Int, reason: String): CompletionStage[?] = { received.add("closed"); null }
      override def onError(socket: WebSocket, error: Throwable): Unit = { val _ = received.add("closed") }
    }

    def open(): Unit = {
      val start                         = get("/_remote/open/start")
      def value(name: String): String   = { val from = start.indexOf(s"\"$name\":\"") + name.length + 4; start.substring(from, start.indexOf('"', from)) }
      received = new LinkedBlockingQueue[String]
      web = client.newWebSocketBuilder().buildAsync(URI.create(s"ws://$server${value("socket")}"), new Heard(received)).get(60, TimeUnit.SECONDS)
      val back = if (page.isEmpty) "" else s"\npage: $page\napplied: $applied"
      send(s"hello\nversion: ${RemoteLine.Version}\nticket: ${value("ticket")}\naddress: /open/office\nlanguage: de\nzone: Europe/Berlin\nwindow: 1200x800$back")
      val welcome = next()
      if (!welcome.startsWith("welcome")) throw new IllegalStateException(s"$welcome instead of a welcome")
      val name = welcome.linesIterator.find(_.startsWith("page: ")).get.substring(6)
      val isNew = name != page
      page = name
      if (isNew) await(() => elements.contains("search"))
    }

    private def send(message: String): Unit = {
      sending.acquire()
      try { val _ = web.sendText(message, true).get(60, TimeUnit.SECONDS) }
      finally sending.release()
      unsaid = 0
    }

    private def next(): String = {
      val message = received.poll(60, TimeUnit.SECONDS)
      if (message == null) throw new IllegalStateException("The server has said nothing for a minute.")
      if (message == "closed" || message.startsWith("goodbye")) throw new IllegalStateException(message.replace('\n', ' '))
      bytes += message.length
      unsaid += message.length
      message
    }

    /** Takes what comes until this is so. Answers the number of the user's message that the last batch answered. */
    private def await(isSo: () => Boolean): Unit = while ({
      val message = next()
      if (message.startsWith("[")) take(message)
      !isSo()
    }) ()

    private var answered = 0

    private def take(batch: String): Unit = {
      val first  = batch.indexOf(',')
      val second = batch.indexWhere(char => char == ',' || char == ']', first + 1)
      applied = batch.substring(1, first).toInt
      answered = batch.substring(first + 1, second).toInt
      if (batch.contains("\"id\",\"open-")) elements.filterInPlace((id, _) => !id.startsWith("open-"))
      if (batch.contains("\"id\",\"")) look(Json.parse(batch))
      if (unsaid > 8 * 1024) send(s"[$applied]")
    }

    /** Finds the elements with an id, and what the page listens to at them. */
    private def look(part: Json): Unit = part match {
      case Json.Arr(parts) =>
        parts match {
          case Vector(node: Json.Num, _: Json.Str, Json.Arr(attributes), _, _, Json.Arr(events), _*) =>
            attributes.grouped(2).collectFirst { case Vector(Json.Str("id"), Json.Str(id)) => id }.foreach { id =>
              val event = events.indexWhere(event => event == Json.Str("input") || event == Json.Str("click"))
              // The last one: a field of a form has one of the form's own before.
              val last = events.lastIndexWhere(_ == events(math.max(event, 0)))
              if (event >= 0) elements(id) = (whole(node), if (events(event) == Json.Str("input")) "input" else "click", events.lift(last + 1).collect { case rule: Json.Num => whole(rule) }.getOrElse(0))
            }
          case _ => ()
        }
        parts.foreach(look)
      case _ => ()
    }

    private def whole(number: Json.Num): Int = number.render.toDouble.toInt

    /** Says something, and waits for the answer. */
    private def does(id: String, text: String | Null): Unit = {
      val (node, event, rule) = elements.getOrElse(id, throw new IllegalStateException(s"There is no '$id'."))
      number += 1
      val fields = if (text == null) "" else { edits += 1; s"$node,$edits,\"$text\"" }
      val since  = System.nanoTime()
      send(s"""[$number,$applied,[$fields],"$event",${if (text == null) "[0,0,1,1]" else "[]"},$node,$rule]""")
      await(() => answered >= number)
      times += ((System.nanoTime() - since) / 1000).toInt
    }

    private def pause(seconds: Double): Unit =
      if (think > 0) Thread.sleep((seconds * think * 1000 * (0.5 + ThreadLocalRandom.current.nextDouble())).toLong)

    private def write(id: String, text: String): Unit = (1 to text.length).foreach { length =>
      does(id, text.substring(0, length))
      pause(0.2)
    }

    /** Searches a customer, opens one, changes the name and saves it. */
    def works(): Unit = {
      write("search", Vector("ada", "bea", "carl", "dora", "emil")(ThreadLocalRandom.current.nextInt(5)))
      pause(1.5)
      val shown = elements.keysIterator.filter(_.startsWith("open-")).toVector
      does(shown(ThreadLocalRandom.current.nextInt(shown.size)), null)
      elements.remove("search")
      pause(1.5)
      write("name", "Anjunar GmbH")
      pause(1)
      does("save", null)
      if (!elements.contains("search")) throw new IllegalStateException("The list is not there again.")
      pause(2)
    }

    /** One that has not to say anything more. */
    def leave(): Unit = {
      send("bye")
      val _ = web.sendClose(WebSocket.NORMAL_CLOSURE, "")
    }

    /** The network is gone. */
    def cut(): Unit = web.abort()

    /** As fast as the connection takes it, until the server ends the page for it. Answers how many messages it was. */
    def floods(until: Long): Long = {
      val (node, event, rule) = elements("search")
      var count = 0L
      try while (System.nanoTime() < until) {
        number += 1
        edits += 1
        send(s"""[$number,$applied,[$node,$edits,"${"x" * 1000}"],"$event",[],$node,$rule]""")
        count += 1
        while (!received.isEmpty) { val message = next(); if (message.startsWith("[")) take(message) }
      } catch { case _: Exception => () }
      count
    }
  }

  // --- the runs ---------------------------------------------------------------------------------------------------------

  private def all(count: Int, atOnce: Int)(does: Int => Unit): Unit = {
    val room   = new Semaphore(atOnce)
    val done   = new CountDownLatch(count)
    val failed = new AtomicInteger
    (0 until count).foreach { index =>
      room.acquire()
      Thread.ofVirtual().start { () =>
        try does(index)
        catch { case error: Throwable => if (failed.incrementAndGet() <= 3) error.printStackTrace() }
        finally { room.release(); done.countDown() }
      }
    }
    done.await()
    if (failed.get > 0) say(s"FAILED: ${failed.get} of $count")
  }

  private def opened(count: Int, think: Double, idle: Long): Vector[User] = {
    val users = Vector.fill(count)(new User(think))
    val since = System.nanoTime()
    all(count, 32)(users(_).open())
    val took = (System.nanoTime() - since) / 1e9
    Thread.sleep(1000)
    val now = measured()
    say(f"$count pages opened in $took%.1f s, ${count / took}%.0f a second; ${(now(0) - idle) / 1024.0 / count}%.0f KiB of the server's memory each, ${now(3)} threads")
    users
  }

  private def report(name: String, times: Seq[Int]): Unit = {
    val sorted              = times.sorted.toArray
    def at(part: Double)    = if (sorted.isEmpty) 0.0 else sorted(math.min(sorted.length - 1, (sorted.length * part).toInt)) / 1000.0
    say(f"$name: ${sorted.length} events; the answer after ${at(0.5)}%.1f ms, 90 %% ${at(0.9)}%.1f, 99 %% ${at(0.99)}%.1f, 99.9 %% ${at(0.999)}%.1f, the last ${at(1)}%.1f")
  }

  private def warm(): Long = {
    // What everybody needs and is made once, and the compiler's work.
    val since = System.nanoTime()
    while (System.nanoTime() - since < 15000000000L) all(16, 16) { _ => val user = new User(0); user.open(); (1 to 5).foreach(_ => user.works()); user.leave() }
    settled()
    // The last ones are still being unmounted, and what is held softly goes with a second collection.
    Thread.sleep(3000)
    val _ = measured()
    measured()(0)
  }

  /** Waits until no page is left. */
  private def settled(): Unit = while (get("/count").takeWhile(_ != ' ') != "0") Thread.sleep(200)

  def work(count: Int, seconds: Int, think: Double, floods: Boolean): Unit = {
    val idle  = warm()
    val users = opened(count, think, idle)
    def phase(name: String): Unit = {
      users.foreach(_.times.clear())
      val before = measured()
      val bytes  = users.map(_.bytes).sum
      val until  = System.nanoTime() + seconds * 1000000000L
      all(count, count) { index =>
        if (think > 0) Thread.sleep(ThreadLocalRandom.current.nextLong(3000))
        while (System.nanoTime() < until) users(index).works()
      }
      val took  = (System.nanoTime() - until) / 1e9 + seconds
      val after = measured()
      val times = users.flatMap(_.times)
      report(name, times)
      say(f"  ${times.size / took}%.0f events a second; ${(after(1) - before(1)) / 1000.0 / took}%.2f processors, ${(after(1) - before(1)) * 1000.0 / times.size}%.0f µs an event; ${(users.map(_.bytes).sum - bytes) / times.size} characters to the browser an event; ${(after(2) - before(2)) / took / 10}%.2f %% of the time collecting")
    }
    phase(s"$count at work")
    if (floods) {
      val until = System.nanoTime() + (seconds + 5) * 1000000000L
      val flood = Thread.ofVirtual().start { () =>
        var pages, messages = 0L
        while (System.nanoTime() < until) {
          val user = new User(0)
          user.open()
          pages += 1
          messages += user.floods(until)
          user.cut()
        }
        say(s"  the flood: $messages messages over $pages pages in ${seconds + 5} s")
      }
      phase(s"$count at work, and one floods")
      flood.join()
    }
    all(count, count)(users(_).leave())
    left(idle)
  }

  /** What is left of the pages, a moment and some seconds after the last one has ended. */
  private def left(idle: Long): Unit = {
    settled()
    val since = System.nanoTime()
    var more  = 0.0
    while ({
      more = (measured()(0) - idle) / 1024.0 / 1024
      say(f"  ${(System.nanoTime() - since) / 1e9}%.0f s after the last page: $more%.1f MiB more than before")
      more > 5 && System.nanoTime() - since < 60000000000L
    }) Thread.sleep(5000)
  }

  def churn(count: Int, atOnce: Int): Unit = {
    val idle = warm()
    for (round <- 1 to 4) {
      val since = System.nanoTime()
      all(count / 4, atOnce) { index =>
        val user = new User(0)
        user.open()
        user.works()
        // Every third is gone without a word.
        if (index % 3 == 0) user.cut() else user.leave()
      }
      val took = (System.nanoTime() - since) / 1e9
      say(f"$round: ${count / 4} pages opened, used and closed in $took%.1f s, ${count / 4 / took}%.0f a second")
    }
    // The cut ones wait for a minute.
    left(idle)
  }

  def back(count: Int): Unit = {
    val idle  = warm()
    val users = opened(count, 0, idle)
    all(count, count)(users(_).works())
    val pages = users.map(_.page)
    users.foreach(_.cut())
    val since = System.nanoTime()
    val times = Array.ofDim[Int](count)
    val again = new AtomicInteger
    all(count, count) { index =>
      // The system takes some hundred connections at a time and refuses others: a player tries again, and so does this one.
      def open(wait: Int): Unit =
        try users(index).open()
        catch {
          case _: java.io.IOException if wait < 10000 =>
            again.incrementAndGet()
            Thread.sleep((wait * (0.5 + ThreadLocalRandom.current.nextDouble() / 2)).toLong)
            open(wait * 2)
        }
      open(250)
      times(index) = ((System.nanoTime() - since) / 1000).toInt
    }
    report("back over another connection", times.toSeq)
    say(s"  ${again.get} attempts were refused, ${users.map(_.page).zip(pages).count(_ == _)} of $count have their page")
    all(count, count)(users(_).works())
    all(count, count)(users(_).leave())
    settled()
  }
}
