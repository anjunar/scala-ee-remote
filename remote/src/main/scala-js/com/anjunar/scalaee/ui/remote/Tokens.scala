package com.anjunar.scalaee.ui.remote

import java.util.Base64
import scala.scalajs.js
import scala.scalajs.js.typedarray.Int8Array

/** The secrets by which a browser finds its page again: 192 random bits, from the engine's `crypto`. */
private[remote] object Tokens {
  def next(): String = {
    val bytes = new Int8Array(24)
    js.Dynamic.global.crypto.getRandomValues(bytes)
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes.toArray)
  }
}
