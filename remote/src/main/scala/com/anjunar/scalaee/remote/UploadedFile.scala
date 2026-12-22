package com.anjunar.scalaee.remote

import java.io.InputStream
import java.nio.file.{Files, Path, StandardCopyOption}

/** A file that a user has sent (docs/ARCHITECTURE.md 7.5). It lies on the server until the component that it came by is
  * gone, or until somebody deletes or moves it.
  *
  * The name and the type are what the browser says, and prove nothing about the content. The name has no directory in it.
  */
final class UploadedFile private[remote] (val name: String, val contentType: String, val size: Long, path: Path, released: UploadedFile => Unit) {

  /** Of the whole content, for as often as it is called. */
  def inputStream: InputStream = Files.newInputStream(path)

  def bytes: Array[Byte] = Files.readAllBytes(path)

  /** Keeps the file, at this place, in place of what is there. */
  def moveTo(target: Path): Unit = {
    val _ = Files.move(path, target, StandardCopyOption.REPLACE_EXISTING)
    released(this)
  }

  def delete(): Unit = {
    val _ = Files.deleteIfExists(path)
    released(this)
  }

  override def toString: String = s"UploadedFile($contentType, $size bytes)"
}

/** A file on its way: `received` of its `size` bytes are here. */
final case class UploadProgress(name: String, received: Long, size: Long)

/** Why a file has not come. */
enum UploadProblem {

  /** It is none of the kinds that the component takes. */
  case NotAccepted(name: String)

  /** It has more bytes than the component takes. */
  case TooLarge(name: String, most: Long)

  /** The page has too much of its user's already, `RemoteSettings.maxFilesSize`. */
  case TooMuch(name: String)

  /** It stopped in the middle. */
  case Interrupted(name: String)

  def name: String
}
