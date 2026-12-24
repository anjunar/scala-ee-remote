package com.anjunar.scalaee.ui.remote.testkit

import com.anjunar.scalaee.ui.component.{AbstractComponent, AbstractCustomComponent}
import com.anjunar.scalaee.ui.dsl.DslLayer
import com.anjunar.scalaee.ui.html.TextComponent.text
import com.anjunar.scalaee.ui.i18n.{I18nConfig, I18nLocale, I18nResolver, I18nRuntime, MessageCatalog}
import com.anjunar.scalaee.ui.remote.{RemoteSettings, RemoteUi}
import com.anjunar.scalaee.ui.router.RouterLink.routerLink
import com.anjunar.scalaee.ui.router.{Route, Router, RouterConfig}
import com.anjunar.scalaee.ui.ssr.UiServer
import org.scalatest.funsuite.AnyFunSuite

import scala.concurrent.{ExecutionContext, Future}

/** What the browser shows as its address while a site in one language goes on, whose addresses name that language or do not. */
class AddressSpec extends AnyFunSuite {
  private val german = I18nConfig(I18nResolver(MessageCatalog.empty), Seq(I18nLocale("de")), I18nLocale("de"))

  private def shown(url: String, localeInPath: Boolean): TestPage = {
    val settings = RemoteSettings.default.withEnvironment(_ => UiServer.environment(I18nRuntime.managed(german)))
    val site     = new RemoteUi(
      visit => new AbstractCustomComponent {
        private given ExecutionContext = visit.environment.executionContext
        private def shows(name: String) = Route.view(s"/$name")(context => Future.successful(Route.component { text(s"This is $name at ${context.url}") {} }))
        private val pages = Seq(
          shows("plants"),
          shows("rose"),
          Route.view("/old-rose")(_ => Future.successful(Route.component { Router.replace("/rose") }))
        )
        private val router = new Router(pages, visit.url, RouterConfig(localeInPath = localeInPath))
        override def compose(): Unit = {
          Router.provide(router)(using this)
          DslLayer.render(this) {
            for (name <- Seq("plants", "rose", "old-rose")) routerLink(s"/$name") { text(s"to $name") {} }
            DslLayer.child(router) {}
          }
        }
      },
      settings
    )
    TestPage(site, url)
  }

  private def isAt(page: TestPage, name: String, address: String): Unit = {
    page.await(page.text.contains(s"This is $name at $address"))
    assert(page.address == address)
  }

  test("an address without the language stays so, wherever the user goes") {
    val page = shown("/plants?q=red", localeInPath = false)
    isAt(page, "plants", "/plants?q=red")
    page.link("to rose").click()
    isAt(page, "rose", "/rose")
    page.back()
    isAt(page, "plants", "/plants?q=red")
    page.forward()
    isAt(page, "rose", "/rose")
    page.link("to old-rose").click()
    isAt(page, "rose", "/rose")
    page.close()
  }

  test("it stays so for a page that is made again, parked, or loaded anew") {
    val page = shown("/plants", localeInPath = false)
    page.link("to rose").click()
    isAt(page, "rose", "/rose")
    assert(page.leaveAlone())
    page.wake()
    isAt(page, "rose", "/rose")
    page.link("to plants").click()
    isAt(page, "plants", "/plants")
    page.remake()
    isAt(page, "plants", "/plants")
    page.back()
    isAt(page, "rose", "/rose")
    page.reload()
    isAt(page, "rose", "/rose")
    assert(page.leaveAlone())
    page.wake()
    page.back()
    isAt(page, "plants", "/plants")
    page.close()
  }

  test("an address with the language is read, and the next one has none") {
    val page = shown("/de/plants", localeInPath = false)
    page.await(page.text.contains("This is plants at /plants"))
    page.link("to rose").click()
    isAt(page, "rose", "/rose")
    page.close()
  }

  test("a site that says nothing of it has the language in its addresses, as before") {
    val page = shown("/plants", localeInPath = true)
    page.link("to rose").click()
    isAt(page, "rose", "/de/rose")
    page.close()
  }
}
