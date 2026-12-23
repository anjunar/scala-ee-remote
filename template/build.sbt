// A page that runs on the server. There is no Scala.js here, and nothing for the browser to be built: its part comes with
// scala-ee-remote.
lazy val counter = project
  .in(file("."))
  .enablePlugins(ScalaEeDevPlugin, ScalaEeRemotePlugin)
  .settings(
    name         := "counter",
    scalaVersion := "3.9.0",
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-remote"         % "0.9.0-SNAPSHOT",
      "com.anjunar"   %% "scala-ee-remote-testkit" % "0.9.0-SNAPSHOT" % Test,
      "org.scalameta" %% "munit"                   % "1.2.0"          % Test
    ),
    run / fork := true,
    // While `sbt dev` runs, a finding is shown over the page.
    devCheck := remoteCheck.value
  )
