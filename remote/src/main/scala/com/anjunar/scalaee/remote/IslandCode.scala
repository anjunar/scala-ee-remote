package com.anjunar.scalaee.remote

import com.anjunar.scalaee.remote.internal.{PlayerFiles, RemoteFilter, ServedFile}
import com.anjunar.scalaee.ui.component.AbstractComponent
import com.anjunar.scalaee.ui.context.Context
import com.anjunar.scalaee.ui.html.HeadEntry

/** What fills an island of a page in the browser (docs/ARCHITECTURE.md 7.6): a program and its style sheets, which the
  * server gives out from the class path.
  *
  * {{{
  * object Charts { val code = IslandCode("charts", getClass, "/com/example/charts.js", "/com/example/charts.css") }
  *
  * RemoteSettings().addIslands(Charts.code)
  * island("sales-chart", Charts.code.entries*) { give("points", points) }
  * }}}
  *
  * The program is a module of the browser's in one file, for instance of a project of the application's own that is linked
  * with Scala.js and says with `IslandElement.define` what it fills. The browser loads it with the first page that has such
  * an island, and only once.
  */
final class IslandCode private (val name: String, val program: String, val styles: Seq[String], beside: Class[?], val hasInlineStyles: Boolean = false) {
  require(name.matches("[A-Za-z0-9_-]+") && name != PlayerFiles.Name, s"The name of an island's code is letters, digits, - and _, and not '${PlayerFiles.Name}'; it is '$name'.")

  private lazy val script: ServedFile      = ServedFile.at(program, name, "js", beside)
  private lazy val sheets: Seq[ServedFile] = styles.zipWithIndex.map((path, index) => ServedFile.at(path, s"$name-$index", "css", beside))

  private[remote] def files: Seq[ServedFile] = script +: sheets

  /** The same code, which writes style sheets of its own into the document (`<style>`). A browser lets it only where the
    * document's content security policy says so, and the one that Remote makes up does then.
    */
  def withInlineStyles: IslandCode = new IslandCode(name, program, styles, beside, hasInlineStyles = true)

  /** What the head of a page with such an island has, for `island` and `islandInput`. */
  def entries(using AbstractComponent): Seq[HeadEntry] = {
    val around = IslandCode.Served.inject.getOrElse(throw new IllegalStateException("The code of an island comes only to a page that runs on the server, and this is none."))
    if (!around.islands.contains(this)) throw new IllegalStateException(s"The page's application does not give out the code of the island '$name': RemoteSettings.addIslands.")
    HeadEntry.module(s"${around.prefix}/${script.name}") +: sheets.map(sheet => HeadEntry.styleSheet(s"${around.prefix}/${sheet.name}"))
  }

  override def toString: String = s"IslandCode($name)"
}

object IslandCode {

  /** `program` and `styles` are places on the class path of `beside`, from its root if they begin with `/`. */
  def apply(name: String, beside: Class[?], program: String, styles: String*): IslandCode = new IslandCode(name, program, styles, beside)

  private[remote] final class Around(val prefix: String, val islands: Seq[IslandCode])
  private[remote] val Served: Context[Around] = Context.create("IslandCode")

  private[remote] def around(contextPath: String, islands: Seq[IslandCode]): Around = new Around(contextPath + RemoteFilter.Prefix, islands)
}
