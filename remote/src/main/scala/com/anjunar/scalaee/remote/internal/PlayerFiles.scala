package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpServletResponse}

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.GZIPOutputStream

/** The player and its style sheet, as this library's build put them into its JAR (docs/ARCHITECTURE.md 6). Their names have
  * their content's hash, so that a browser keeps them as long as it likes.
  */
private[remote] object PlayerFiles {

  final class PlayerFile(base: String, extension: String, val contentType: String) {
    val content: Array[Byte] = {
      val stream = PlayerFiles.getClass.getResourceAsStream(s"/com/anjunar/scalaee/remote/$base.$extension")
      if (stream == null) throw new IllegalStateException(s"The library's JAR has no $base.$extension.")
      try stream.readAllBytes()
      finally stream.close()
    }
    val zipped: Array[Byte] = {
      val bytes = new ByteArrayOutputStream(content.length / 2)
      val zip   = new GZIPOutputStream(bytes)
      zip.write(content)
      zip.close()
      bytes.toByteArray
    }
    val name: String = s"$base-${HexFormat.of.formatHex(MessageDigest.getInstance("SHA-256").digest(content), 0, 8)}.$extension"

    /** Whether a browser asks for this file, or for the one it was in another version. */
    def isMeant(asked: String): Boolean = asked.startsWith(s"$base-") && asked.endsWith(s".$extension")
  }

  val player: PlayerFile = new PlayerFile("player", "js", "text/javascript; charset=UTF-8")
  val styles: PlayerFile = new PlayerFile("player", "css", "text/css; charset=UTF-8")

  def serve(name: String, request: HttpServletRequest, response: HttpServletResponse): Unit =
    Seq(player, styles).find(_.isMeant(name)) match {
      case Some(file) if request.method == "GET" || request.method == "HEAD" =>
        val zips = request.getHeaders("Accept-Encoding").flatMap(_.split(',')).exists(_.trim.takeWhile(_ != ';') == "gzip")
        response.contentType = file.contentType
        response.setHeader("X-Content-Type-Options", "nosniff")
        response.setHeader("Vary", "Accept-Encoding")
        // A document from before an update asks for the file it knew.
        response.setHeader("Cache-Control", if (name == file.name) "public, max-age=31536000, immutable" else "no-cache")
        if (zips) response.setHeader("Content-Encoding", "gzip")
        val content = if (zips) file.zipped else file.content
        response.contentLength = content.length.toLong
        response.outputStream.write(content)
      case _ => response.sendError(HttpServletResponse.SC_NOT_FOUND)
    }
}
