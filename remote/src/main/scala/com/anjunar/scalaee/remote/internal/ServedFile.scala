package com.anjunar.scalaee.remote.internal

import com.anjunar.scalaee.servlet.http.{HttpServletRequest, HttpServletResponse}

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.GZIPOutputStream

/** A file for browsers that a JAR has (docs/ARCHITECTURE.md 6). Its name has its content's hash, so that a browser keeps it
  * as long as it likes.
  */
private[remote] final class ServedFile(base: String, extension: String, val content: Array[Byte]) {
  val zipped: Array[Byte] = {
    val bytes = new ByteArrayOutputStream(content.length / 2)
    val zip   = new GZIPOutputStream(bytes)
    zip.write(content)
    zip.close()
    bytes.toByteArray
  }
  val name: String = s"$base-${HexFormat.of.formatHex(MessageDigest.getInstance("SHA-256").digest(content), 0, ServedFile.HashLength)}.$extension"

  /** Whether a browser asks for this file, or for the one it was in another version. */
  def isMeant(asked: String): Boolean =
    asked.length == name.length && asked.startsWith(s"$base-") && asked.endsWith(s".$extension")

  def serve(asked: String, request: HttpServletRequest, response: HttpServletResponse): Unit =
    if (request.method != "GET" && request.method != "HEAD") response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED)
    else {
      val zips = request.getHeaders("Accept-Encoding").flatMap(_.split(',')).exists(_.trim.takeWhile(_ != ';') == "gzip")
      response.contentType = if (extension == "js") "text/javascript; charset=UTF-8" else "text/css; charset=UTF-8"
      response.setHeader("X-Content-Type-Options", "nosniff")
      response.setHeader("Vary", "Accept-Encoding")
      // A document from before an update asks for the file it knew.
      response.setHeader("Cache-Control", if (asked == name) "public, max-age=31536000, immutable" else "no-cache")
      if (zips) response.setHeader("Content-Encoding", "gzip")
      val sent = if (zips) zipped else content
      response.contentLength = sent.length.toLong
      response.outputStream.write(sent)
    }
}

private[remote] object ServedFile {
  private final val HashLength = 8

  /** The file that the class path has at this place. */
  def at(path: String, base: String, extension: String, beside: Class[?]): ServedFile = {
    val stream = beside.getResourceAsStream(path)
    if (stream == null) {
      val hint = if (System.getProperty("org.graalvm.nativeimage.imagecode") == null) "" else " A native image has only the files that a reachability-metadata.json names."
      throw new IllegalStateException(s"The class path has no $path.$hint")
    }
    try new ServedFile(base, extension, stream.readAllBytes())
    finally stream.close()
  }
}
