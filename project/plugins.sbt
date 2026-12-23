// Scala EE Remote: the versions the siblings build with on sbt 2.1.
// Scala EE Reflection's plug-in describes the WebSocket endpoint.
addSbtPlugin("com.anjunar" % "sbt-scala-ee-reflection" % "1.1.0")
// The container's plug-in describes the beans of the pages with CDI and of the sample; it enables Reflection's.
addSbtPlugin("com.anjunar" % "sbt-scala-ee-cdi" % "1.1.0")
// The browser's program and the pages of the browser tests. An application needs no Scala.js.
addSbtPlugin("org.scala-js" % "sbt-scalajs" % "1.23.0")
// Signing for Maven Central, as in the siblings. The keys stay with the owner; nothing in this build signs or publishes
// on its own.
addSbtPlugin("com.github.sbt" % "sbt-pgp" % "2.4.0")
