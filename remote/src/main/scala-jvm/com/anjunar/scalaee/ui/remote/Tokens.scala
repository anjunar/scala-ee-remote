package com.anjunar.scalaee.ui.remote

import java.security.SecureRandom
import java.util.Base64

/** The secrets by which a browser finds its page again: 192 random bits. */
private[remote] object Tokens {
  private val random = new SecureRandom

  def next(): String = {
    val bytes = new Array[Byte](24)
    random.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)
  }
}
