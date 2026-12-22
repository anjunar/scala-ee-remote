package com.anjunar.scalaee.remote.internal

/** The player and its style sheet, as this library's build put them into its JAR (docs/ARCHITECTURE.md 6). */
private[remote] object PlayerFiles {
  final val Name = "player"

  val player: ServedFile = file("js")
  val styles: ServedFile = file("css")

  private def file(extension: String): ServedFile =
    ServedFile.at(s"/com/anjunar/scalaee/remote/$Name.$extension", Name, extension, PlayerFiles.getClass)
}
