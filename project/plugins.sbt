// Scala EE Remote (docs/ARCHITECTURE.md 3): the versions the siblings build with on sbt 2.1.
// Scala EE Reflection's plug-in describes the WebSocket endpoint.
addSbtPlugin("com.anjunar" % "sbt-scala-ee-reflection" % "1.1.0")
// CDI's plug-in describes the beans of the module for CDI, and of the tests.
addSbtPlugin("com.anjunar" % "sbt-scala-ee-cdi" % "1.1.0")
// The player and what a page of an application's own shows a remote page with. An application needs no Scala.js.
addSbtPlugin("org.scala-js" % "sbt-scalajs" % "1.23.0")
// `remoteCheck` for the pages of the tests, from the sources of the plugin.
Compile / unmanagedSourceDirectories ++= Seq("java", "scala").map(baseDirectory.value.getParentFile / "sbt-scala-ee-remote" / "src" / "main" / _)
// Signing for Maven Central, as in the siblings. The keys stay with the owner; nothing in this build signs or publishes
// on its own.
addSbtPlugin("com.github.sbt" % "sbt-pgp" % "2.4.0")
