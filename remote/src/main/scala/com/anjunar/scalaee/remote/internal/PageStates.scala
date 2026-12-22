package com.anjunar.scalaee.remote.internal

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, DataInputStream, DataOutputStream, IOException}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{FileAlreadyExistsException, Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.zip.{DeflaterOutputStream, InflaterInputStream}
import javax.crypto.{Cipher, Mac}
import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}
import scala.concurrent.duration.FiniteDuration

/** What a page was when it ended: where its browser was, and what it remembers (docs/ARCHITECTURE.md 5.4); `isAll` is false
  * if that would have been too much.
  */
private[remote] final case class PageState(address: String, entries: Seq[(String, String)], isAll: Boolean = true)

/** Writes the state of a page for its browser to keep, and reads it when it is back. The browser cannot read it, change it
  * or use it for somebody else: it is encrypted, for this application and this user, and good for a while only.
  *
  * @param secrets the first one encrypts, the others are from before and still open what they closed
  */
private[remote] final class PageStates(
    application: String,
    secrets: Seq[Array[Byte]],
    lifetime: FiniteDuration,
    now: () => Long = () => System.currentTimeMillis()
) {
  import PageStates.*

  /** For the states of one page, one after the other. Its key is its own, so that a number is enough to never encrypt two
    * of them alike.
    */
  final class Sealer private[PageStates] (user: Option[String]) {
    private val salt  = RemoteRandom.bytes(SaltLength)
    private val key   = keyOf(secrets.head, salt)
    private var count = 0L

    def seal(state: PageState): String = {
      val bytes = new ByteArrayOutputStream
      val out   = new DataOutputStream(new DeflaterOutputStream(bytes))
      out.writeLong(now() + lifetime.toMillis)
      writeText(out, user.fold("-")("+" + _))
      writeText(out, state.address)
      out.writeBoolean(state.isAll)
      out.writeInt(state.entries.size)
      state.entries.foreach { (name, value) => writeText(out, name); writeText(out, value) }
      out.close()
      count += 1
      val nonce     = ByteBuffer.allocate(NonceLength).putLong(4, count).array
      val encrypted = cipher(Cipher.ENCRYPT_MODE, key, nonce).doFinal(bytes.toByteArray)
      Base64.getUrlEncoder.withoutPadding.encodeToString(Array(Version) ++ salt ++ nonce ++ encrypted)
    }
  }

  def sealer(user: Option[String]): Sealer = new Sealer(user)

  /** What a page of this user's left. */
  def read(text: String, user: Option[String]): Reading =
    try {
      val bytes = Base64.getUrlDecoder.decode(text)
      if (bytes.length <= 1 + SaltLength + NonceLength || bytes(0) != Version) Reading.Lost
      else {
        val salt      = bytes.slice(1, 1 + SaltLength)
        val nonce     = bytes.slice(1 + SaltLength, 1 + SaltLength + NonceLength)
        val encrypted = bytes.drop(1 + SaltLength + NonceLength)
        secrets.iterator.flatMap(secret => decrypted(keyOf(secret, salt), nonce, encrypted)).nextOption().fold(Reading.Lost)(open(_, user))
      }
    } catch { case _: IllegalArgumentException => Reading.Lost }

  private def decrypted(key: SecretKeySpec, nonce: Array[Byte], encrypted: Array[Byte]): Option[Array[Byte]] =
    try Some(cipher(Cipher.DECRYPT_MODE, key, nonce).doFinal(encrypted))
    catch { case _: GeneralSecurityException => None }

  private def open(bytes: Array[Byte], user: Option[String]): Reading =
    try {
      val in    = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes)))
      val until = in.readLong()
      val whose = textFrom(in)
      if (whose != user.fold("-")("+" + _)) Reading.Foreign
      else if (until <= now()) Reading.Lost
      else {
        val address = textFrom(in)
        val isAll   = in.readBoolean()
        Reading.Found(PageState(address, Seq.fill(in.readInt())(textFrom(in) -> textFrom(in)), isAll))
      }
    } catch { case _: IOException => Reading.Lost }

  private def cipher(mode: Int, key: SecretKeySpec, nonce: Array[Byte]): Cipher = {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(mode, key, new GCMParameterSpec(128, nonce))
    cipher.updateAAD(s"scala-ee-remote $application".getBytes(UTF_8))
    cipher
  }
}

private[remote] object PageStates {

  /** What has become of a state that a browser brings back. */
  enum Reading {
    case Found(state: PageState)

    /** It is somebody else's, who used this browser before: nothing to speak of. */
    case Foreign

    /** It is too old, or was written with a secret that this server does not have. */
    case Lost
  }

  private final val Version: Byte = 2
  private final val SaltLength    = 16
  private final val NonceLength   = 12

  /** What a secret has at least, in bytes. */
  final val SecretLength = 32

  private def keyOf(secret: Array[Byte], salt: Array[Byte]): SecretKeySpec = {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(new SecretKeySpec(secret, "HmacSHA256"))
    mac.update("scala-ee-remote page state".getBytes(UTF_8))
    new SecretKeySpec(mac.doFinal(salt), "AES")
  }

  private def writeText(out: DataOutputStream, text: String): Unit = {
    val bytes = text.getBytes(UTF_8)
    out.writeInt(bytes.length)
    out.write(bytes)
  }

  private def textFrom(in: DataInputStream): String = {
    val length = in.readInt()
    val bytes  = in.readNBytes(length)
    if (bytes.length != length) throw new IOException("The state ends too early.")
    new String(bytes, UTF_8)
  }

  /** The secret in this file, which is made with the first start: nobody but the server's own user should read it. */
  def secretIn(file: Path): Array[Byte] = {
    if (!Files.exists(file)) {
      val text = RemoteRandom.text(RemoteRandom.bytes(SecretLength))
      Option(file.toAbsolutePath.getParent).foreach(Files.createDirectories(_))
      try {
        if (file.getFileSystem.supportedFileAttributeViews.contains("posix"))
          Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        else Files.createFile(file)
        Files.writeString(file, text)
      } catch { case _: FileAlreadyExistsException => () } // another server at the same time
    }
    val secret = Files.readString(file).trim.getBytes(UTF_8)
    require(secret.length >= SecretLength, s"The secret in $file is shorter than $SecretLength characters.")
    secret
  }
}
