package com.anjunar.scalaee.ui.remote

/** The JSON of the messages to the client, written as it comes: no document is built for it. */
private[remote] final class JsonText {
  private val out = new java.lang.StringBuilder(256)

  /** Punctuation, numbers and JSON that is written already. */
  def raw(text: String): JsonText = { out.append(text); this }
  def raw(char: Char): JsonText   = { out.append(char); this }
  def number(value: Int): JsonText = { out.append(value); this }

  def string(text: String): JsonText = {
    out.append('"')
    var i = 0
    while (i < text.length) {
      val c = text.charAt(i)
      c match {
        case '"'  => out.append("\\\"")
        case '\\' => out.append("\\\\")
        case '\n' => out.append("\\n")
        case '\r' => out.append("\\r")
        case '\t' => out.append("\\t")
        // A surrogate without its other half is no text that a WebSocket message can carry.
        case _ if c < ' ' || Character.isSurrogate(c) && !isPaired(text, i) =>
          out.append("\\u")
          var shift = 12
          while (shift >= 0) {
            out.append("0123456789abcdef".charAt((c >> shift) & 0xf))
            shift -= 4
          }
        case _ => out.append(c)
      }
      i += 1
    }
    out.append('"')
    this
  }

  /** A property's value: text, a number, a boolean or `null`. */
  def value(value: Any): JsonText = value match {
    case null            => raw("null")
    case truth: Boolean  => raw(if (truth) "true" else "false")
    case text: String    => string(text)
    case number: Double  => raw(if (number.isNaN || number.isInfinite) "null" else number.toString)
    case number: Float   => raw(if (number.isNaN || number.isInfinite) "null" else number.toString)
    case other           => raw(other.toString)
  }

  def isEmpty: Boolean          = out.length == 0
  override def toString: String = out.toString

  private def isPaired(text: String, i: Int): Boolean =
    if (Character.isHighSurrogate(text.charAt(i))) i + 1 < text.length && Character.isLowSurrogate(text.charAt(i + 1))
    else i > 0 && Character.isHighSurrogate(text.charAt(i - 1))
}
