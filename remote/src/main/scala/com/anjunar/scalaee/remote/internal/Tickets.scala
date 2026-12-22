package com.anjunar.scalaee.remote.internal

import java.nio.charset.StandardCharsets.UTF_8
import java.security.{MessageDigest, SecureRandom}
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Who a page belongs to: the browser's HTTP session, by a name that Remote gives it, and who is signed in. A page answers
  * to its owner only.
  */
private[remote] final case class Owner(session: Option[String], user: Option[String])

/** The tickets that a document carries (docs/ARCHITECTURE.md 7.1): that this server gave it to this owner, not longer than a
  * day ago. A page opens for a ticket only, not for whoever can reach the address. The secret is the process's, so that a
  * restart ends them all; the browser gets another one then.
  */
private[remote] final class Tickets(application: String, now: () => Long = () => System.currentTimeMillis()) {
  private val key = new SecretKeySpec(RemoteRandom.bytes(32), Tickets.Algorithm)

  def issue(owner: Owner): String = {
    val until = now() + Tickets.Lifetime
    s"$until.${sign(until, owner)}"
  }

  def isValid(ticket: String, owner: Owner): Boolean = {
    val dot = ticket.indexOf('.')
    dot > 0 && dot < 20 && {
      val until = ticket.substring(0, dot).toLongOption.getOrElse(0L)
      until > now() && MessageDigest.isEqual(ticket.substring(dot + 1).getBytes(UTF_8), sign(until, owner).getBytes(UTF_8))
    }
  }

  private def sign(until: Long, owner: Owner): String = {
    val mac = Mac.getInstance(Tickets.Algorithm)
    mac.init(key)
    // The length before each part: no two owners are written the same way.
    val parts = Seq(application, until.toString, owner.session.fold("-")("+" + _), owner.user.fold("-")("+" + _))
    RemoteRandom.text(mac.doFinal(parts.map(part => s"${part.length}:$part").mkString.getBytes(UTF_8)))
  }
}

private object Tickets {
  final val Algorithm = "HmacSHA256"
  final val Lifetime  = 24L * 60 * 60 * 1000
}

private[remote] object RemoteRandom {
  private val random = new SecureRandom

  def bytes(count: Int): Array[Byte] = {
    val bytes = new Array[Byte](count)
    random.nextBytes(bytes)
    bytes
  }

  def text(bytes: Array[Byte]): String = Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)

  /** A name nobody guesses. */
  def name(): String = text(bytes(16))
}
