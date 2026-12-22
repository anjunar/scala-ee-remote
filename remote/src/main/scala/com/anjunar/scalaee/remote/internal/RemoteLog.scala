package com.anjunar.scalaee.remote.internal

/** The log `com.anjunar.scalaee.remote`. It names a page by its address without the query, and no user. */
private[remote] object RemoteLog {
  private val log = System.getLogger("com.anjunar.scalaee.remote")

  def error(message: String, cause: Throwable): Unit = log.log(System.Logger.Level.ERROR, message, cause)
  def warning(message: String): Unit                 = log.log(System.Logger.Level.WARNING, message)
  def debug(message: String): Unit                   = log.log(System.Logger.Level.DEBUG, message)
}
