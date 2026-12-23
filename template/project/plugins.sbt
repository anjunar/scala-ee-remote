// `sbt dev`: builds, starts the server, watches the sources, and shows a change in the browser at once.
addSbtPlugin("com.anjunar" % "sbt-scala-ee-dev" % "1.2.0-SNAPSHOT")
// `sbt remoteCheck`: finds what compiles and cannot run on a server.
addSbtPlugin("com.anjunar" % "sbt-scala-ee-remote" % "0.9.0-SNAPSHOT")
