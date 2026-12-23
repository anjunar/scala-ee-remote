// Scala EE Remote: root build (docs/ARCHITECTURE.md 3).
//
// Layout
//   remote        scala-ee-remote: the pages, their WebSocket, the document (4, 5). JVM. Its JAR has the linked player, so
//                 that an application needs no Scala.js.
//   remote-cdi    scala-ee-remote-cdi: CDI's beans in a page, in the page's own request and the browser's session (7.4). JVM.
//   remote-ember  scala-ee-remote-ember: the editor Ember as a field of a page (7.7). JVM. Its JAR has the linked editor.
//   remote-testkit  scala-ee-remote-testkit: uses a page in a test, without a browser and without a network (8). JVM.
//   sbt-scala-ee-remote  the sbt plugin with remoteCheck (8.2). The metabuild compiles the same sources.
//   player        scala-ee-remote-player: the browser's end (6) and the component that shows a remote page within a page of
//                 the browser's. Scala.js.
//   player-app    the program that `remote`'s JAR has. Not published.
//   ember-island  the program that `remote-ember`'s JAR has: the editor in its element. Not published.
//   shared        what both ends say to each other about the connection (5.2), a source directory of both.
//   player-tests  a page in the browser that shows one of the server's, for the browser checks. Not published.
//   remote-tests  the unit tests (MUnit) and the server of the browser checks (npm/browser-tests). Not published.
//   template      an application of its own: a counter, without Scala.js (docs/guide). Not a part of this build.
//
// Checks
//   remoteTests/test   the server's end over real sockets
//   playerCheck        the player's size against its budget (B-R1), and what the editor has
//   reflectionCheck    scans the published JARs for reflection at run time (project/ReflectionScan.scala)
//   npm/browser-tests  Playwright in Chromium, Firefox and WebKit; needs remoteTests/testServerClasspath and
//                      playerTests/fastLinkJS
//
// Release: the version is in version.sbt; `publishAllLocal` publishes to the local Ivy repository, and `publishAllSigned`
// stages signed for Maven Central, where scripts/publish-central.ps1 brings the bundle to. Nothing here publishes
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

// Scala EE UI 1.2 is where a page can run without a browser (its module remote), and Scala EE Servlet 1.1.1 leaves nothing in
// the container of CDI (docs/ARCHITECTURE.md 8.4).
lazy val uiV        = "1.2.0"
lazy val emberV     = "3.7.0"
lazy val webSocketV = "1.1.0"
lazy val servletV   = "1.1.1"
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
      // The status of a document is what the page's router says (4.5).
      "com.anjunar" %% "scala-ee-ui-browser-router" % uiV,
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

/** The editor Ember in the browser, for an element of the page's (7.7). As the player, a classic script that the Closure
  * compiler has made small; a browser takes it as a module as well.
  */
lazy val emberIsland = project
  .in(file("ember-island"))
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "scala-ee-remote-ember-island",
    notPublished,
    scalaJSUseMainModuleInitializer := true,
    Compile / mainClass := Some("com.anjunar.scalaee.remote.ember.client.EmberMain"),
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.NoModule).withESFeatures(_.withESVersion(ESVersion.ES2021)).withSourceMap(false)),
    Compile / fullLinkJS / scalaJSLinkerConfig ~= (_.withClosureCompiler(true): @scala.annotation.nowarn),
    libraryDependencies ++= Seq(
      "com.anjunar" %% "scala-ee-ui-browser"                % uiV,
      "com.anjunar" %% "scala-ee-ui-ember-document-control" % emberV,
      "com.anjunar" %% "scala-ee-ui-ember-ribbon"           % emberV,
      "com.anjunar" %% "scala-ee-ui-ember-browser-handles"  % emberV,
      "com.anjunar" %% "scala-ee-ui-ember-page"             % emberV,
      "com.anjunar" %% "scala-ee-ui-ember-icons"            % emberV
    )
  )

/** The editor as a field of a page of the server's (7.7). */
lazy val remoteEmber = project
  .in(file("remote-ember"))
  .dependsOn(remote)
  .settings(
    name := "scala-ee-remote-ember",
    // The editor's icons (META-INF/licenses).
    licenses += License.Apache2,
    libraryDependencies += "com.anjunar" %% "scala-ee-ui-browser-forms" % uiV,
    Compile / resourceGenerators += Def.task {
      val _         = (emberIsland / Compile / fullLinkJS).value
      val linked    = (emberIsland / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value
      val converter = fileConverter.value
      val jars      = (emberIsland / Compile / dependencyClasspath).value.map(entry => converter.toPath(entry.data).toFile)
      val target    = (Compile / resourceManaged).value / "com" / "anjunar" / "scalaee" / "remote" / "ember"
      val script    = target / "ember.js"
      val styles    = target / "ember.css"
      def sheet(module: String): String = {
        val jar     = jars.find(_.getName.startsWith(s"scala-ee-ui-$module" + "_")).getOrElse(throw new MessageOnlyException(s"The editor's class path has no $module."))
        val archive = new java.util.zip.ZipFile(jar)
        try new String(archive.getInputStream(archive.getEntry(s"$module.css")).readAllBytes(), "UTF-8")
        finally archive.close()
      }
      IO.write(script, IO.read(linked / "main.js"))
      IO.write(styles, sheet("ember-toolbar") + "\n" + sheet("ember-ribbon") + "\n" + IO.read((emberIsland / baseDirectory).value / "src" / "main" / "css" / "ember.css"))
      Seq(script, styles)
    }.taskValue
  )

/** The pages in a test (8). */
lazy val remoteTestkit = project
  .in(file("remote-testkit"))
  .dependsOn(remote)
  .settings(
    name := "scala-ee-remote-testkit",
    libraryDependencies ++= Seq(
      "com.anjunar" %% "scala-ee-ui-remote-testkit" % uiV,
      "com.anjunar" %% "scala-ee-servlet-testkit"   % servletV
    )
  )

/** `remoteCheck` for the build of an application (8.2). */
lazy val sbtScalaEeRemote = project
  .in(file("sbt-scala-ee-remote"))
  .enablePlugins(SbtPlugin)
  .settings(
    name := "sbt-scala-ee-remote",
    // sbt's own code has no explicit nulls.
    scalacOptions -= "-Yexplicit-nulls",
    // The code that the test looks at, as an application with pages for both would have it.
    libraryDependencies ++= Seq(
      "com.anjunar"   % "scala-ee-ui-browser_3"   % uiV    % Test,
      "org.scalameta" %% "munit"                   % munitV % Test
    )
  )

lazy val testServerClasspath = taskKey[File]("Writes the test server's class path to target/test-server.classpath, for npm/browser-tests.")

/** The unit tests and the server of the browser checks. */
lazy val remoteTests = project
  .in(file("remote-tests"))
  .dependsOn(remoteCdi, remoteEmber, remoteTestkit % Test)
  .enablePlugins(ScalaEeCdiPlugin, ScalaEeRemotePlugin)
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
      // The documents of Ember's editor on the server (7.7).
      "com.anjunar"   %% "scala-ee-ui-ember-document-formats" % emberV,
      // The table with 100,000 rows of a database.
      "org.xerial"     % "sqlite-jdbc"                    % "3.54.1.0",
      // Forms over its entities (5.4), and pages that ask a database themselves (5.3).
      "com.anjunar"   %% "scala-ee-orm-json-mapper"     % ormV   % Test,
      "com.anjunar"   %% "scala-ee-orm-sqlite-jdbc"     % ormV   % Test,
      "com.anjunar"   %% "scala-ee-orm-ddl"             % ormV   % Test,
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

lazy val publishedProjects = Seq("remote", "remoteCdi", "remoteEmber", "remoteTestkit", "player", "sbtScalaEeRemote")

lazy val reflectionCheck = taskKey[Unit]("Reads the class files of the published JARs and fails where one uses reflection at run time.")
lazy val playerCheck     = taskKey[Unit]("The player's size against its budget, 60 KiB with gzip (B-R1).")

lazy val root = project
  .in(file("."))
  .aggregate(remote, remoteCdi, remoteEmber, remoteTestkit, sbtScalaEeRemote, player, playerApp, emberIsland, playerTests, remoteTests)
  .settings(
    name := "scala-ee-remote-root",
    notPublished,
    addCommandAlias("publishAllLocal", publishedProjects.map(_ + "/publishLocal").mkString(";", ";", "")),
    addCommandAlias("publishAllSigned", publishedProjects.map(_ + "/publishSigned").mkString(";", ";", "")),
    reflectionCheck := Def.uncached {
      val converter = fileConverter.value
      val jars      = (Compile / packageBin).all(ScopeFilter(inProjects(publishedProjects.filterNot(_ == "sbtScalaEeRemote").map(LocalProject(_))*))).value
      ReflectionScan.run(jars.map(jar => converter.toPath(jar).toFile), Nil, (ThisBuild / baseDirectory).value / "target" / "reflection-scan.txt", streams.value.log)
    },
    playerCheck := Def.uncached {
      val _      = (remote / Compile / managedResources).value
      val _      = (remoteEmber / Compile / managedResources).value
      val log    = streams.value.log
      val player = (remote / Compile / resourceManaged).value / "com" / "anjunar" / "scalaee" / "remote" / "player.js"
      val editor = (remoteEmber / Compile / resourceManaged).value / "com" / "anjunar" / "scalaee" / "remote" / "ember" / "ember.js"
      def size(name: String, file: File): Double = {
        val bytes = new java.io.ByteArrayOutputStream
        val zip   = new java.util.zip.GZIPOutputStream(bytes)
        zip.write(IO.readBytes(file))
        zip.close()
        val kib = bytes.size / 1024.0
        log.info(f"The $name has $kib%.1f KiB with gzip, ${file.length / 1024.0}%.1f KiB without.")
        kib
      }
      size("editor", editor)
      if (size("player", player) > 60) throw new MessageOnlyException("The player is larger than its budget of 60 KiB.")
    }
  )
