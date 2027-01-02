package com.anjunar.scalaee.ui.remote

/** What the pages' server says at the application's start and end (docs/ARCHITECTURE.md 16.6): on Scala.js, which
  * has no `System.Logger`, lines on the standard error stream, and only where the system property
  * `com.anjunar.scalaee.log` is `info` or `debug` (`System.setProperty` before the application starts).
  */
private[remote] object StartupLog {
  private def level: String | Null = System.getProperty("com.anjunar.scalaee.log")

  def tellsDebug: Boolean = level == "debug"
  def tellsInfo: Boolean  = level == "info" || tellsDebug

  def say(message: String): Unit = System.err.println(s"[scala-ee-ui-remote] $message")

  inline def debug(inline message: String): Unit = if (tellsDebug) say(message)
  inline def info(inline message: String): Unit  = if (tellsInfo) say(message)

  /** How long something took that began at `System.nanoTime` `begun`. */
  def since(begun: Long): String = s"${(System.nanoTime() - begun) / 1000000L} ms"
}
