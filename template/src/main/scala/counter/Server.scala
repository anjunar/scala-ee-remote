package counter

import com.anjunar.scalaee.http.handlers.{PathHandler, ResourceHandler}
import com.anjunar.scalaee.http.{HttpServer, ResourceManager}
import com.anjunar.scalaee.remote.{Remote, RemoteSettings}
import com.anjunar.scalaee.servlet.container.Servlets

import scala.concurrent.Await
import scala.concurrent.duration.*

/** Starts the server, on this computer only. */
object Server:
  def main(args: Array[String]): Unit =
    val info = Servlets.deployment
    // Everybody may open the page: this one has no login.
    Remote.install(info, RemoteSettings().setTitle("Counter").addStyles("/files/counter.css").setAnonymous(true))(_ => new Counter)

    val container = Servlets.newContainer().addDeployment(info)
    container.deploy()
    val files  = new ResourceHandler(ResourceManager.directory("public"))
    val server = HttpServer.builder
      .addHttpListener(sys.env.get("PORT").fold(8080)(_.toInt), "127.0.0.1")
      .setHandler(new PathHandler().addPrefixPath("/", container.start()).addPrefixPath("/files", files))
      .build()

    val port = Await.result(server.start(), 10.seconds).head.address.port
    println(s"The counter is at http://localhost:$port/")
