// A page that runs on the server. There is no Scala.js here, and nothing for the browser to be built: its part comes with
// scala-ee-remote.
lazy val counter = project
  .in(file("."))
  .settings(
    name         := "counter",
    scalaVersion := "3.9.0",
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-remote" % "0.9.0-SNAPSHOT",
      "org.scalameta" %% "munit"           % "1.2.0" % Test
    ),
    run / fork := true
  )
