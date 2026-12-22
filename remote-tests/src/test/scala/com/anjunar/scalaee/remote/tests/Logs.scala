package com.anjunar.scalaee.remote.tests

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.logging.{Handler, LogRecord, Logger}
import scala.jdk.CollectionConverters.*

/** What is logged meanwhile. */
object Logs {
  private val logger = Logger.getLogger("com.anjunar.scalaee.remote")

  def during(body: => Unit): Seq[String] = {
    val messages = new ConcurrentLinkedQueue[String]
    val handler  = new Handler {
      def publish(record: LogRecord): Unit = { val _ = messages.add(record.getMessage + Option(record.getThrown).fold("")(error => s" $error")) }
      def flush(): Unit                    = ()
      def close(): Unit                    = ()
    }
    logger.addHandler(handler)
    try body
    finally logger.removeHandler(handler)
    messages.asScala.toSeq
  }
}
