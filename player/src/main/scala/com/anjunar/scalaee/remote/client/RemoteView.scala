package com.anjunar.scalaee.remote.client

import com.anjunar.scalaee.property.Subscription
import com.anjunar.scalaee.ui.browser.{DomNodes, Rendering, UrlScope}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.ElementComponent
import org.scalajs.dom

/** A page that runs on the server, within a page that runs in the browser (docs/ARCHITECTURE.md 6.5): for an application
  * that has a client already and wants a part of it on the server.
  *
  * {{{
  * Route.lasting(admin)(_ => Future.successful(Route.component(remoteView("/_remote/admin/start"))))
  * }}}
  *
  * Without an address of its own the page has the one of the application around it: it goes where the application's router
  * goes, and takes the router along when it goes elsewhere by itself. That needs a route that lasts, or each address is
  * another page. With an address it shows that page, and where it goes from there is nobody's business.
  *
  * It is empty in a server render. The player's style sheet belongs into the application's document.
  */
final class RemoteView private[client] (start: String, address: String) extends ElementComponent {
  val tagName: String = "div"

  override def compose(): Unit = ()

  override def afterCompose(): Unit =
    if (Rendering.isBrowser(using this)) {
      val element = DomNodes.raw(host).asInstanceOf[dom.Element]
      val scope   = if (address.isEmpty) UrlScope.current(using this) else None
      val place   = if (scope.isEmpty) new Place(address) else new ScopePlace(scope.get, this, element)
      val client  = RemoteClient.ask(element, start, place)
      val _       = own(Subscription.onClose(client.close()))
    }
}

/** Shows a page of the application whose start is at `start`: the one at `address`, or without one the page for the address
  * of the application around it. Where there is none, it is the application's first page.
  */
def remoteView(start: String, address: String = "")(using AbstractComponent): RemoteView =
  DslLayer.child(new RemoteView(start, address)) {}
