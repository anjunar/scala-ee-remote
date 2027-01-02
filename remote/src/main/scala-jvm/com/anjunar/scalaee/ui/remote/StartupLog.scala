package com.anjunar.scalaee.ui.remote

import java.lang.System.Logger.Level
import java.lang.System.Logger.Level.{DEBUG, INFO}

/** What the pages' server says at the application's start and end (docs/ARCHITECTURE.md 16.6): on the JVM to
  * the `System.Logger` `com.anjunar.scalaee.ui.remote`, so that the application's logging decides what is seen and where. Looked up at
  * each use, so that a native image keeps no logger of the image builder; the methods are inline, so that a log record
  * names the code that says something and not this object.
  */
private[remote] object StartupLog {
  def logger: System.Logger = System.getLogger("com.anjunar.scalaee.ui.remote")

  def tellsDebug: Boolean = logger.isLoggable(DEBUG)
  def tellsInfo: Boolean  = logger.isLoggable(INFO)

  inline def debug(inline message: String): Unit = if (tellsDebug) write(DEBUG, message)
  inline def info(inline message: String): Unit  = if (tellsInfo) write(INFO, message)

  /** A line that the application's logging cannot write goes to the standard error stream and never ends the start: in a
    * native image the JDK's own formatter fails with an `Error` where the image has no date names for the computer's
    * language.
    */
  inline def write(level: Level, inline message: String): Unit = {
    val line = message
    try logger.log(level, line)
    catch { case e: Error => aside(e, line) }
  }

  def aside(e: Error, line: String): Unit = {
    val inImage = System.getProperty("org.graalvm.nativeimage.imagecode") == "runtime"
    if (e.isInstanceOf[LinkageError] || (inImage && !e.isInstanceOf[VirtualMachineError])) System.err.println("[scala-ee-ui-remote] " + line)
    else throw e
  }

  /** How long something took that began at `System.nanoTime` `begun`. */
  def since(begun: Long): String = s"${(System.nanoTime() - begun) / 1000000L} ms"
}
