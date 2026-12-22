// Scala EE Remote: root build (docs/ARCHITECTURE.md 3).
//
// Layout
//   remote        scala-ee-remote: the pages, their WebSocket, the document (4, 5). JVM. Its JAR has the linked player, so
//                 that an application needs no Scala.js.
//   remote-cdi    scala-ee-remote-cdi: CDI's beans in a page, in the page's own request and the browser's session (7.4). JVM.
//   player        scala-ee-remote-player: the browser's end (6) and the component that shows a remote page within a page of
//                 the browser's. Scala.js.
//   player-app    the program that `remote`'s JAR has. Not published.
//   shared        what both ends say to each other about the connection (5.2), a source directory of both.
//   player-tests  a page in the browser that shows one of the server's, for the browser checks. Not published.
//   remote-tests  the unit tests (MUnit) and the server of the browser checks (npm/browser-tests). Not published.
//   template      an application of its own: a counter, without Scala.js (docs/guide). Not a part of this build.
//
// Checks
//   remoteTests/test   the server's end over real sockets
//   playerCheck        the player's size against its budget (B-R1)
//   reflectionCheck    scans the published JARs for reflection at run time (project/ReflectionScan.scala)
//   npm/browser-tests  Playwright in Chromium, Firefox and WebKit; needs remoteTests/testServerClasspath and
//                      playerTests/fastLinkJS
//
// Release: the version is in version.sbt; `publishAllLocal` publishes to the local Ivy repository. Nothing here publishes
// anywhere else without the owner.

import com.jsuereth.sbtpgp.PgpKeys.gpgCommand
import org.scalajs.linker.interface.{ESVersion, ModuleKind}

lazy val scalaV = "3.9.0"

ThisBuild / organization         := "com.anjunar"
ThisBuild / organizationName     := "Anjunar"
ThisBuild / organizationHomepage := Some(uri("https://github.com/anjunar"))
ThisBuild / description   := "Scala EE Remote: pages of Scala EE UI that run on the server, for a browser that shows them over a WebSocket."
ThisBuild / homepage      := Some(uri("https://github.com/anjunar/scala-ee-remote"))
ThisBuild / scmInfo       := Some(ScmInfo(uri("https://github.com/anjunar/scala-ee-remote"), "scm:git:https://github.com/anjunar/scala-ee-remote.git"))
ThisBuild / developers    := List(Developer("anjunar", "Patrick Bittner", "", uri("https://github.com/anjunar")))
ThisBuild / licenses      := List(License.MIT)
ThisBuild / pomIncludeRepository := { _ => false }
ThisBuild / publishMavenStyle    := true
ThisBuild / publishTo := {
  if (isSnapshot.value) Some("central-snapshots" at "https://central.sonatype.com/repository/maven-snapshots/")
  else localStaging.value
}
// Signing with the owner's GnuPG: GPG_COMMAND, else the Windows default installation, else gpg on the PATH.
Global / gpgCommand := {
  val windowsDefault = file("C:/Program Files/GnuPG/bin/gpg.exe")
  sys.env.get("GPG_COMMAND")
    .orElse(if (windowsDefault.exists()) Some(windowsDefault.getAbsolutePath) else None)
    .getOrElse("gpg")
}
ThisBuild / versionScheme := Some("early-semver")
ThisBuild / scalaVersion  := scalaV
ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked", "-Wunused:imports,privates,locals", "-Yexplicit-nulls")

// Scala EE UI 1.3 is where a page can run without a browser (its module remote).
lazy val uiV        = "1.3.0-SNAPSHOT"
lazy val webSocketV = "1.1.0"
lazy val servletV   = "1.1.0"
lazy val mapperV    = "1.1.0"
lazy val ormV       = "1.1.0"
lazy val munitV     = "1.2.0"

lazy val notPublished  = Seq(publish / skip := true)
lazy val sharedSources = Compile / unmanagedSourceDirectories += (ThisBuild / baseDirectory).value / "shared" / "src" / "main" / "scala"

/** The browser's end (6). */
lazy val player = project
  .in(file("player"))
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "scala-ee-remote-player",
    sharedSources,
    libraryDependencies += "com.anjunar" %% "scala-ee-ui-remote" % uiV,
    // An application of its own takes the style sheet from here.
    Compile / unmanagedResourceDirectories += baseDirectory.value / "src" / "main" / "css"
  )

/** The program in the server's JAR, a classic script. The Closure compiler makes it small, 25 KiB with gzip. Scala.js will
  * drop it one day; without it the program had 36 KiB when it had 19 with it, which is within the budget as well (B-R1).
  */
lazy val playerApp = project
  .in(file("player-app"))
  .dependsOn(player)
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "scala-ee-remote-player-app",
    notPublished,
    scalaJSUseMainModuleInitializer := true,
    Compile / mainClass := Some("com.anjunar.scalaee.remote.client.PlayerMain"),
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.NoModule).withESFeatures(_.withESVersion(ESVersion.ES2021)).withSourceMap(false)),
    Compile / fullLinkJS / scalaJSLinkerConfig ~= (_.withClosureCompiler(true): @scala.annotation.nowarn)
  )

/** A page in the browser that shows one of the server's (6.5). */
lazy val playerTests = project
  .in(file("player-tests"))
  .dependsOn(player)
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "scala-ee-remote-player-tests",
    notPublished,
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule).withSourceMap(false)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := (ThisBuild / baseDirectory).value / "target" / "player-tests",
    libraryDependencies ++= Seq("scala-ee-ui-browser-controls", "scala-ee-ui-browser-router").map("com.anjunar" %% _ % uiV)
  )

/** The server's end (4, 5). */
lazy val remote = project
  .in(file("remote"))
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name            := "scala-ee-remote",
    sharedSources,
    reflectionScope := ReflectionScope.Annotated,
    libraryDependencies ++= Seq(
      "com.anjunar" %% "scala-ee-ui-remote"        % uiV,
      "com.anjunar" %% "scala-ee-ui-forms"         % uiV,
      "com.anjunar" %% "scala-ee-websocket"        % webSocketV,
      "com.anjunar" %% "scala-ee-json-mapper-time" % mapperV
    ),
    Compile / resourceGenerators += Def.task {
      val _      = (playerApp / Compile / fullLinkJS).value
      val linked = (playerApp / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val target = (Compile / resourceManaged).value / "com" / "anjunar" / "scalaee" / "remote"
      val script = target / "player.js"
      val styles = target / "player.css"
      IO.write(script, IO.read(linked / "main.js"))
      IO.write(styles, IO.read((player / baseDirectory).value / "src" / "main" / "css" / "player.css"))
      Seq(script, styles)
    }.taskValue
  )

/** CDI in the pages (7.4). */
lazy val remoteCdi = project
  .in(file("remote-cdi"))
  .dependsOn(remote)
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name            := "scala-ee-remote-cdi",
    reflectionScope := ReflectionScope.Annotated,
    libraryDependencies ++= Seq(
      "com.anjunar" %% "scala-ee-ui-cdi"      % uiV,
      "com.anjunar" %% "scala-ee-servlet-cdi" % servletV
    )
  )

lazy val testServerClasspath = taskKey[File]("Writes the test server's class path to target/test-server.classpath, for npm/browser-tests.")

/** The unit tests and the server of the browser checks. */
lazy val remoteTests = project
  .in(file("remote-tests"))
  .dependsOn(remoteCdi)
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name            := "scala-ee-remote-tests",
    notPublished,
    reflectionScope := ReflectionScope.Annotated,
    cdiApplication  := true,
    Test / scalacOptions -= "-Yexplicit-nulls",
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-ui-browser-controls" % uiV,
      "com.anjunar"   %% "scala-ee-ui-browser-forms"    % uiV,
      "com.anjunar"   %% "scala-ee-ui-browser-router"   % uiV,
      "com.anjunar"   %% "scala-ee-ui-browser-viewport" % uiV,
      "com.anjunar"   %% "scala-ee-ui-rest"             % uiV,
      // Forms over its entities (5.4), without a database.
      "com.anjunar"   %% "scala-ee-orm-json-mapper"     % ormV   % Test,
      "org.scalameta" %% "munit"                        % munitV % Test
    ),
    testServerClasspath := Def.uncached {
      val converter = fileConverter.value
      val entries   = (Runtime / fullClasspath).value.map(entry => converter.toPath(entry.data).toFile.getAbsolutePath)
      val out       = (ThisBuild / baseDirectory).value / "target" / "test-server.classpath"
      IO.write(out, entries.mkString(java.io.File.pathSeparator))
      out
    }
  )

lazy val publishedProjects = Seq("remote", "remoteCdi", "player")

lazy val reflectionCheck = taskKey[Unit]("Reads the class files of the published JARs and fails where one uses reflection at run time.")
lazy val playerCheck     = taskKey[Unit]("The player's size against its budget, 60 KiB with gzip (B-R1).")

lazy val root = project
  .in(file("."))
  .aggregate(remote, remoteCdi, player, playerApp, playerTests, remoteTests)
  .settings(
    name := "scala-ee-remote-root",
    notPublished,
    addCommandAlias("publishAllLocal", publishedProjects.map(_ + "/publishLocal").mkString(";", ";", "")),
    reflectionCheck := Def.uncached {
      val converter = fileConverter.value
      val jars      = (Compile / packageBin).all(ScopeFilter(inProjects(publishedProjects.map(LocalProject(_))*))).value
      ReflectionScan.run(jars.map(jar => converter.toPath(jar).toFile), Nil, (ThisBuild / baseDirectory).value / "target" / "reflection-scan.txt", streams.value.log)
    },
    playerCheck := Def.uncached {
      val _     = (remote / Compile / managedResources).value
      val file  = (remote / Compile / resourceManaged).value / "com" / "anjunar" / "scalaee" / "remote" / "player.js"
      val bytes = new java.io.ByteArrayOutputStream
      val zip   = new java.util.zip.GZIPOutputStream(bytes)
      zip.write(IO.readBytes(file))
      zip.close()
      val kib = bytes.size / 1024.0
      streams.value.log.info(f"The player has $kib%.1f KiB with gzip, ${file.length / 1024.0}%.1f KiB without.")
      if (kib > 60) throw new MessageOnlyException("The player is larger than its budget of 60 KiB.")
    }
  )
