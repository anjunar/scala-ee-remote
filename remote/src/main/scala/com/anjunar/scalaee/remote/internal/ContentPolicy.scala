package com.anjunar.scalaee.remote.internal

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Base64

/** Changes a content security policy, whoever has written it. */
private[remote] object ContentPolicy {

  /** The policy that lets the browser take this one style sheet, which is written into the document, besides those that it
    * allows. The digest names the text, so that no other gets in.
    */
  def withStyle(policy: String, styles: String): String = {
    val digest     = s"'sha256-${Base64.getEncoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(styles.getBytes(UTF_8)))}'"
    val directives = policy.split(';').toVector.map(_.trim).filter(_.nonEmpty)
    def find(name: String): Option[String] = directives.find(_.takeWhile(!_.isWhitespace).equalsIgnoreCase(name))
    find("style-src-elem").orElse(find("style-src")) match {
      case Some(known) =>
        val sources = known.split("\\s+").toVector.drop(1)
        if (isOpen(sources)) policy
        else directives.map(directive => if (directive == known) (known.takeWhile(!_.isWhitespace) +: allowing(sources, digest)).mkString(" ") else directive).mkString("; ")
      case None =>
        find("default-src").map(_.split("\\s+").toVector.drop(1)) match {
          // Nothing keeps a style sheet out.
          case None                              => policy
          case Some(sources) if isOpen(sources) => policy
          case Some(sources)                     => (directives :+ ("style-src" +: allowing(sources, digest)).mkString(" ")).mkString("; ")
        }
    }
  }

  /** Whether the document's own style sheets are allowed, all of them: a digest beside it would end that. */
  private def isOpen(sources: Seq[String]): Boolean =
    sources.exists(_.equalsIgnoreCase("'unsafe-inline'")) && !sources.exists(source => source.startsWith("'nonce-") || source.startsWith("'sha"))

  private def allowing(sources: Seq[String], digest: String): Seq[String] = sources.filterNot(_.equalsIgnoreCase("'none'")) :+ digest
}
