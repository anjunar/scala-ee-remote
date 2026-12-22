package com.anjunar.scalaee.remote.ember.client

import com.anjunar.scalaee.ui.browser.IslandElement
import org.scalajs.dom

/** The program that the JAR of `scala-ee-remote-ember` has for the browser (docs/ARCHITECTURE.md 7.7). */
object EmberMain {
  final val TagName = "ember-document"

  def main(args: Array[String]): Unit = {
    takeStyles()
    IslandElement.define(TagName)(new EmberIsland(_))
  }

  /** The ribbon writes its style sheet into the head itself, unless something there has its id: it is a part of this
    * program's own sheet, which the page links, so that no policy of the page's is in the way.
    */
  private def takeStyles(): Unit = if (dom.document.getElementById(RibbonStyles) == null) {
    val sign = dom.document.createElement("meta")
    sign.id = RibbonStyles
    val _ = dom.document.head.appendChild(sign)
  }

  private final val RibbonStyles = "ember-ribbon-styles"
}
