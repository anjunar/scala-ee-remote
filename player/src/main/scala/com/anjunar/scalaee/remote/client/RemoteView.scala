package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.ui.browser.{DomNodes, Rendering}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.ElementComponent
import org.scalajs.dom

/** A page that runs on the server, within a page that runs in the browser (docs/ARCHITECTURE.md 6.5): for an application
  * that has a client already and wants a part of it on the server.
  *
  * {{{
  * remoteView("/_remote/admin/start", "/admin/customers")
  * }}}
  *
  * It is empty in a server render. The player's style sheet belongs into the application's document.
  */
final class RemoteView private[client] (start: String, address: String) extends ElementComponent {
  val tagName: String = "div"

  override def compose(): Unit = ()

  override def afterCompose(): Unit =
    if (Rendering.isBrowser(using this)) {
      val client = RemoteClient.ask(DomNodes.raw(host).asInstanceOf[dom.Element], start, address)
      val _      = own(Subscription.onClose(client.close()))
    }
}

/** Shows a page of the application whose start is at `start`; `address` is empty for its first page. */
def remoteView(start: String, address: String = "")(using AbstractComponent): RemoteView =
  DslLayer.child(new RemoteView(start, address)) {}
