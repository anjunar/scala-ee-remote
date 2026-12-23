import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest

import sbt.*

/** Writes the linked program of `remote-client` as a source of `remote`: `RemoteClientSource`, its text in parts that fit
  * into a class file, and a hash that names it.
  */
object RemoteClientSource {
  def generate(program: File, directory: File): Seq[File] = {
    // The map's name would make every browser with open tools ask for a file that is not served.
    val text = IO.read(program, UTF_8).linesIterator.filterNot(_.startsWith("//# sourceMappingURL")).mkString("\n")
    val hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)).take(6).map(b => f"$b%02x").mkString
    val parts = text.grouped(8000).map(literal).mkString(",\n    ")
    val source =
      s"""package com.anjunar.scalaee.ui.remote
         |
         |/** Generated from the module `remote-client`: the browser's program, linked and minified. */
         |private[remote] object RemoteClientSource {
         |  def hash: String = "$hash"
         |  def parts: Vector[String] = Vector(
         |    $parts
         |  )
         |}
         |""".stripMargin
    val target = directory / "remote-client" / "RemoteClientSource.scala"
    if (!target.exists() || IO.read(target, UTF_8) != source) IO.write(target, source, UTF_8)
    Seq(target)
  }

  private def literal(text: String): String =
    text.map {
      case '"'                      => "\\\""
      case '\\'                     => "\\\\"
      case '\n'                     => "\\n"
      case '\r'                     => "\\r"
      case '\t'                     => "\\t"
      case c if c < ' ' || c > '~' => f"\\u${c.toInt}%04x"
      case c                        => c.toString
    }.mkString("\"", "", "\"")
}
