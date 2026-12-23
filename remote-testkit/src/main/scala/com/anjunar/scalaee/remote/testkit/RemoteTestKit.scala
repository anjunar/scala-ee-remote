package com.anjunar.scalaee.remote.testkit

import com.anjunar.scalaee.http.testing.TestResponse
import com.anjunar.scalaee.remote.internal.{RemoteFilter, RemoteLog}
import com.anjunar.scalaee.remote.{PageRequest, Remote, RemotePages, RemoteSettings}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets, Source}
import com.anjunar.scalaee.servlet.testkit.{ServletTestKit, TestClient, TestServer}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.remote.LivePage

import java.util.concurrent.ConcurrentLinkedQueue

/** Uses the pages of an application in a test, without a browser and without a network (docs/ARCHITECTURE.md 8):
  *
  * {{{
  * val page = RemoteTestKit.open(new Counter)
  * page.button("More").click()
  * assert(page.text.contains("1"))
  * page.close()
  * }}}
  *
  * A page runs as it does for its users, in its own turns and its own scope, and what it shows goes over the same wire.
  * Only the browser is another one, `Screen` of Scala EE UI: it has no style sheets, no layout, and none of the programs of
  * an island.
  */
object RemoteTestKit {

  /** A component as the only page of an application, which is built once and has no document of its own (`RemoteSettings.htmlFirst`). */
  def open(content: => AbstractComponent): TestPage = open(RemoteSettings().setAnonymous(true).setHtmlFirst(false))(_ => content)

  /** An application of its own with one page open, which ends with it. */
  def open(settings: RemoteSettings, address: String = "/")(content: PageRequest => AbstractComponent): TestPage = {
    val info = Servlets.deployment
    if (settings.secrets.isEmpty) settings.setSecret("The secret of the tests, which is none.")
    Remote.install(info, settings)(content)
    val site = deploy(info)
    try site.browser().openPage(address, endsSite = true)
    catch { case error: Throwable => site.stop(); throw error }
  }

  /** Starts a deployment with everything that is in it, its sign-in and its container as well, on a server without a
    * network.
    */
  def deploy(info: DeploymentInfo): TestSite = {
    val filter = info.filters.find(_.name == RemoteFilter.Name).map(_.source) match {
      case Some(Source.Factory(factory)) => factory.createInstance().instance.asInstanceOf[RemoteFilter]
      case _                             => throw new IllegalArgumentException("The deployment has no remote application; call Remote.install before.")
    }
    new TestSite(filter, info.contextPath.stripSuffix("/"), ServletTestKit.deploy(info, blocking = true))
  }
}

/** A deployment that runs for a test.
  *
  * @param server
  *   answers requests that are nobody's, and has the clock of the sessions
  */
final class TestSite private[testkit] (filter: RemoteFilter, private[testkit] val contextPath: String, val server: TestServer) {
  private[testkit] val failures = new ConcurrentLinkedQueue[Throwable]

  // The page that a test uses says what has failed in it, and the log as well.
  filter.pages.foreach { pages =>
    val before = pages.settings.errors
    pages.settings.setErrors { (error, where) =>
      failures.add(error)
      before match {
        case Some(handler) => handler.handle(error, where)
        case None          => RemoteLog.error(s"$where failed.", error)
      }
    }
  }

  private[testkit] def pages(application: String): RemotePages =
    filter.pages.find(_.settings.name == application).getOrElse(throw new IllegalArgumentException(s"The deployment has no remote application '$application'."))

  /** Somebody else with a browser of their own: nobody is signed in there yet. */
  def browser(): TestBrowser = new TestBrowser(this, server.client())

  /** Opens a page in a browser of its own. */
  def open(address: String = "/"): TestPage = browser().open(address)

  def stop(): Unit = server.stop()
}

/** Somebody's browser: its cookies, and what it says of itself to every page. */
final class TestBrowser private[testkit] (private[testkit] val site: TestSite, private[testkit] val client: TestClient) {
  var language: String = "en"
  var timeZone: String = "Europe/Berlin"
  var width: Int       = 1200
  var height: Int      = 800

  /** A request without a page, for a sign-in or a file. */
  def get(address: String, headers: (String, String)*): TestResponse = client.get(address, (("Accept-Language" -> language) +: headers)*)

  def post(address: String, body: String, contentType: String = "application/x-www-form-urlencoded", headers: (String, String)*): TestResponse =
    client.post(address, body, contentType, headers*)

  /** Gets the document at this address, following where it is sent, and opens the page in it. What the document says is in
    * `TestPage.document`, also for a page that the server answers with another status than 200.
    */
  def open(address: String = "/"): TestPage = openPage(address, endsSite = false)

  private[testkit] def openPage(address: String, endsSite: Boolean): TestPage = {
    var at       = LivePage.written(address)
    var response = get(at)
    var left     = 10
    while (response.status >= 300 && response.status < 400 && left > 0) {
      at = response.header("Location").getOrElse(throw new AssertionError(s"$at answers ${response.status} without an address.")).replaceFirst("^https?://[^/]*", "")
      response = get(at)
      left -= 1
    }
    val start = """data-remote="([^"]*)"""".r.findFirstMatchIn(response.text).map(_.group(1).nn.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'").replace("&amp;", "&"))
    if (start.isEmpty)
      throw new AssertionError(s"There is no remote page at $at: the server answers ${response.status}, ${response.text.take(500)}")
    val page = new TestPage(this, TestBrowser.application(start.get), at, endsSite, Some(response))
    // One that waits for its user comes alive here at once, as with the first sign of one.
    page.begin(if (start.get.contains("\"ticket\":")) start.get else this.start(TestBrowser.application(start.get)))
    page
  }

  /** Opens the page of this application at an address, as a page of the browser's does that shows it (`remoteView`): there
    * need not be a document.
    */
  def openView(address: String, application: String = "app"): TestPage = {
    val page = new TestPage(this, application, LivePage.written(address), false, None)
    page.begin(start(application))
    page
  }

  private[testkit] def start(application: String): String = {
    val pages    = site.pages(application)
    val response = get(s"${site.contextPath}${RemoteFilter.Prefix}/${pages.settings.name}/start")
    if (response.status != 200) throw new AssertionError(s"The application '$application' opens no page: the server answers ${response.status}.")
    response.text
  }
}

private[testkit] object TestBrowser {

  /** A value of what a page starts with. */
  def value(start: String, name: String): String =
    s""""$name":"([^"]*)"""".r.findFirstMatchIn(start).fold(throw new AssertionError(s"A page's start has no '$name': $start"))(_.group(1).nn.replace("\\/", "/"))

  def application(start: String): String = value(start, "socket").stripSuffix("/socket").split('/').last
}

/** A file that a page has given to its user, or that a user gives to a page. */
final class TestFile(val name: String, val contentType: String, val content: Array[Byte]) {
  def text: String = new String(content, "UTF-8")

  override def toString: String = s"$name ($contentType, ${content.length} bytes)"
}

object TestFile {
  def apply(name: String, contentType: String, content: String): TestFile = new TestFile(name, contentType, content.getBytes("UTF-8"))
}
