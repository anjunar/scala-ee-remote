package com.anjunar.scalaee.remote.tests

import com.anjunar.scalaee.http.HttpServer
import com.anjunar.scalaee.reflection.Reflection
import com.anjunar.scalaee.json.mapper.spi.{AccessControl, ConstraintFacts, ObjectValidator}
import com.anjunar.scalaee.json.mapper.{JsonMapper, Problem, ValidationScope}
import com.anjunar.scalaee.reflection.ClassDescriptor
import com.anjunar.scalaee.remote.{Remote, RemoteSettings}
import com.anjunar.scalaee.servlet.container.{DeploymentInfo, Servlets}
import com.anjunar.scalaee.servlet.http.{HttpServlet, HttpServletRequest, HttpServletResponse}
import com.anjunar.scalaee.websocket.container.WebSocketDeploymentInfo
import com.anjunar.scalaee.websocket.{OnMessage, ServerEndpoint, Session}
import munit.FunSuite

import scala.concurrent.Await
import scala.concurrent.duration.*

@ServerEndpoint("/echo")
class EchoSocket {
  @OnMessage
  def received(text: String, session: Session): Unit = { val _ = session.sendText(s"echo $text") }
}

/** For a mapper that is none for forms. */
private object Strict extends ObjectValidator {
  def validateChanges(obj: AnyRef, changes: Map[String, Any], scope: ValidationScope, groups: Seq[Class[?]]): Seq[Problem] = Nil
  def validate(obj: AnyRef, groups: Seq[Class[?]]): Seq[Problem]                                                            = Nil
  def constraints(owner: ClassDescriptor[?], member: String): ConstraintFacts                                             = ConstraintFacts.none
}

/** How an application gets into a deployment, and out of it. */
class DeploymentSuite extends FunSuite {

  private def serving(info: DeploymentInfo)(body: String => Unit): Unit = {
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val handler = manager.start()
    val server  = HttpServer.builder.addHttpListener(0, "127.0.0.1").setHandler(handler).build()
    val address = s"127.0.0.1:${Await.result(server.start(), 10.seconds).head.address.port}"
    try body(address)
    finally {
      manager.stop()
      val _ = Await.ready(server.stop(), 10.seconds)
    }
  }

  private def open: RemoteSettings = RemoteSettings().setAnonymous(true)

  test("the application's own endpoints and a remote page live in one deployment") {
    val info    = Servlets.deployment
    val sockets = WebSocketDeploymentInfo().addEndpoint(Reflection.of[EchoSocket])
    Remote.install(info, open.setWebSockets(sockets))(TestPages.of)
    sockets.install(info)
    serving(info) { address =>
      val visitor = new Visitor(address)
      val echo    = visitor.connect("/echo")
      echo.say("tea?")
      echo.expect("echo tea?")
      val line = visitor.open("/")
      line.expectBatch("\"add\"")
      line.click("add")
      line.expectBatch("\"1\"")
    }
  }

  test("an application that is only shown within another has no documents, and leaves the addresses to that one") {
    object Site extends HttpServlet {
      override protected def doGet(request: HttpServletRequest, response: HttpServletResponse): Unit = response.writer.write(s"the site's ${request.requestURI}")
    }
    val info = Servlets.deployment.addServlet(Servlets.servlet("site", Site).addMapping("/"))
    Remote.install(info, open.setDocuments(false))(TestPages.of)
    serving(info) { address =>
      val visitor = new Visitor(address)
      assertEquals(visitor.get("/crm/customers").body, "the site's /crm/customers")
      visitor.open("/crm/customers", Visitor.read(visitor.get("/_remote/app/start").body)).expectBatch("/crm/customers")
    }
  }

  test("what is installed in the wrong order says so") {
    val before = Servlets.deployment
    WebSocketDeploymentInfo().addEndpoint(Reflection.of[EchoSocket]).install(before)
    assert(intercept[IllegalStateException](Remote.install(before, open)(TestPages.of)).getMessage.contains("setWebSockets"))
    val named = Servlets.deployment
    val own   = WebSocketDeploymentInfo().addEndpoint(Reflection.of[EchoSocket])
    own.install(named)
    assert(intercept[IllegalStateException](Remote.install(named, open.setWebSockets(own))(TestPages.of)).getMessage.contains("after Remote"))
    val twice = Servlets.deployment
    Remote.install(twice, open)(TestPages.of)
    assert(intercept[IllegalArgumentException](Remote.install(twice, open)(TestPages.of)).getMessage.contains("setName"))
  }

  test("settings that cannot be are refused") {
    for (settings <- Seq(open.setName("a/b"), open.setName(""), open.setPath("shop"), open.setPath("/shop/"), open.setTexts(Map.empty), open.setMaxPages(0), open.setGrace(0.seconds), open.setSecret("short"),
      open.setHiddenFor(0.seconds), open.setMaxStateSize(1200 * 1024), open.setMaxMessageSize(256 * 1024), open.setFormMapper(JsonMapper.builder.access(AccessControl.permitAll).validator(Strict).build())))
      intercept[IllegalArgumentException](Remote.install(Servlets.deployment, settings)(TestPages.of))
  }

  test("a deployment that stops says goodbye, and is gone") {
    val info   = Servlets.deployment
    val pages  = Remote.install(info, open)(TestPages.of)
    var line: Visitor#Line = null
    var alive              = new java.util.concurrent.atomic.AtomicInteger
    serving(info) { address =>
      line = new Visitor(address).open("/")
      line.expectBatch("\"add\"")
      assertEquals(pages.size, 1)
      assertEquals(pages.connected, 1)
      alive = TestPages.living(address.dropWhile(_ != ':').drop(1).toInt)
      assertEquals(alive.get, 1)
    }
    assertEquals(line.reason(), "stop")
    assertEquals(pages.size, 0)
    val until = System.nanoTime + 5000000000L
    while (alive.get > 0 && System.nanoTime < until) Thread.sleep(20)
    assertEquals(alive.get, 0)
  }

  test("a deployment below a context path keeps to it") {
    val info = Servlets.deployment.setContextPath("/shop")
    Remote.install(info, open.setPath("/office"))(TestPages.of)
    val manager = Servlets.newContainer().addDeployment(info)
    manager.deploy()
    val root   = new com.anjunar.scalaee.http.handlers.PathHandler().addPrefixPath("/shop", manager.start())
    val server = HttpServer.builder.addHttpListener(0, "127.0.0.1").setHandler(root).build()
    val address = s"127.0.0.1:${Await.result(server.start(), 10.seconds).head.address.port}"
    try {
      val visitor = new Visitor(address)
      assertEquals(visitor.start("/shop/office").socket, "/shop/_remote/app/socket")
      val line = visitor.open("/shop/office/desk?x")
      line.expectBatch("/shop/office/desk?x de")
      assertEquals(visitor.get("/shop/elsewhere").statusCode, 404)
    } finally {
      manager.stop()
      val _ = Await.ready(server.stop(), 10.seconds)
    }
  }
}
