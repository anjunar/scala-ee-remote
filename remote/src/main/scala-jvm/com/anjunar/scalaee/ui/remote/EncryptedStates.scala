package com.anjunar.scalaee.ui.remote

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{FileAlreadyExistsException, Files, Path}
import java.security.{GeneralSecurityException, SecureRandom}
import java.util.Base64
import javax.crypto.spec.{GCMParameterSpec, SecretKeySpec}
import javax.crypto.{Cipher, Mac}
import scala.concurrent.duration.{DurationInt, FiniteDuration}

/** What pages remember, encrypted with a secret of the application's (docs/ARCHITECTURE.md 16.12):
  *
  * {{{
  * RemoteSettings.default.withStates(EncryptedStates.in(Path.of("data", "remote.key")))
  * }}}
  *
  * All servers behind one address need the same secret, and so does the next release.
  *
  * @param secrets  each with 32 bytes at least. The first encrypts; those after it are from before, and still open what they closed
  * @param lifetime how long a browser may bring it back
  */
final class EncryptedStates(secrets: Seq[Array[Byte]], lifetime: FiniteDuration = 1.day) extends RemoteStates {
  import EncryptedStates.*

  require(secrets.nonEmpty && secrets.forall(_.length >= 32), "The states of pages need a secret of 32 bytes at least.")

  // Each has a key of its own, made from the secret and `salt`: so no two are ever encrypted alike.
  def close(state: String, user: Option[String]): String = {
    val salt = new Array[Byte](SaltLength)
    random.nextBytes(salt)
    val text  = state.getBytes(UTF_8)
    val plain = ByteBuffer.allocate(8 + text.length).putLong(System.currentTimeMillis + lifetime.toMillis).put(text).array
    Base64.getEncoder.encodeToString(salt ++ cipher(Cipher.ENCRYPT_MODE, secrets.head, salt, user).doFinal(plain))
  }

  def open(closed: String, user: Option[String]): Option[String] =
    try {
      val (salt, encrypted) = Base64.getDecoder.decode(closed).splitAt(SaltLength)
      secrets.iterator.flatMap(opened(_, salt, encrypted, user)).nextOption().map(ByteBuffer.wrap).filter(_.getLong > System.currentTimeMillis)
        .map(UTF_8.decode(_).toString)
    } catch { case _: IllegalArgumentException => None }

  private def opened(secret: Array[Byte], salt: Array[Byte], encrypted: Array[Byte], user: Option[String]): Option[Array[Byte]] =
    try Some(cipher(Cipher.DECRYPT_MODE, secret, salt, user).doFinal(encrypted))
    catch { case _: GeneralSecurityException => None }

  private def cipher(mode: Int, secret: Array[Byte], salt: Array[Byte], user: Option[String]): Cipher = {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(new SecretKeySpec(secret, "HmacSHA256"))
    mac.update("scala-ee-remote state".getBytes(UTF_8))
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(mode, new SecretKeySpec(mac.doFinal(salt), "AES"), new GCMParameterSpec(128, new Array[Byte](12)))
    // For another user it does not open.
    cipher.updateAAD(user.fold("-")("+" + _).getBytes(UTF_8))
    cipher
  }
}

object EncryptedStates {
  private final val SaltLength = 16
  private val random           = new SecureRandom

  /** With the secret in this file, which the first start makes. Nobody but the server's own user should read it, and it belongs into no
    * repository.
    */
  def in(file: Path): EncryptedStates = {
    if (!Files.exists(file)) {
      val directory = Files.createDirectories(file.toAbsolutePath.getParent)
      val secret    = new Array[Byte](32)
      random.nextBytes(secret)
      // A temporary file is its owner's alone. It gets its name when all of it is there, unless another server was faster.
      val made = Files.createTempFile(directory, file.getFileName.toString, ".new")
      try { Files.writeString(made, Base64.getEncoder.encodeToString(secret)); Files.move(made, file) }
      catch { case _: FileAlreadyExistsException => () }
      finally { val _ = Files.deleteIfExists(made) }
    }
    new EncryptedStates(Seq(Files.readString(file).trim.getBytes(UTF_8)))
  }
}
