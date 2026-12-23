// Scala EE Remote: root build (docs/ARCHITECTURE.md).
//
// Layout
//   remote         scala-ee-remote: the pages that live on the server and their WebSocket endpoint (16.2, 16.3). It carries
//                  the browser's program as text, so that an application needs no Scala.js. For the JVM; its Scala.js row is
//                  for the browser tests, which run a page and its browser in one document.
//   remote-client  the browser's program (16.4), the same for every application. Not published by itself.
//   remote-cdi     scala-ee-remote-cdi: the contexts of CDI around a page (16.9). For the JVM.
//   remote-forms   scala-ee-remote-forms: what was entered in a form over a model comes back in the page that is made again
//                  (16.12). For the JVM.
//   remote-testkit scala-ee-remote-testkit: a page in a test, used as its user does it, without a browser (16.10). For the JVM.
//   sample         an application with a sign-in, on a server of its own: `sbt sample/run`. Its tests are those of the
//                  whole way, from the browser's request to the page and back. Not published.
//   browser-tests  the pages of the Playwright suite in npm/browser-tests. Not published.
//
// The code came from Scala EE UI, where it was scala-ee-ui-remote up to 84badb7. It stands on what Scala EE UI will be in
// 1.3: two openings that it needs there, the nodes of a server render and the cookies of the browser that shows a tree, are
// in no release yet. So this build compiles Scala EE UI from its repository, at exactly the commit below, and publishes
// nothing yet: an artifact would name a version of Scala EE UI that does not exist.
//
// Checks
//   remote/testFull remoteJS/testFull   the page's end, on the JVM and on Node.js
//   remoteForms/testFull                the entries of a form, against the record as it is by now
//   remoteTestkit/testFull sample/testFull   the test kit, and with it the whole way on a server
//   npm/browser-tests                   Playwright; needs browserTests/fastLinkJS and sample/sampleClasspath

import com.jsuereth.sbtpgp.PgpKeys.gpgCommand
import org.scalajs.linker.interface.ModuleKind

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
ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked")

lazy val webSocketV      = "1.1.0"
lazy val reflectionV     = "1.1.0"
lazy val servletV        = "1.1.1"
lazy val cdiV            = "1.1.0"
lazy val scalajsDomV     = "2.8.1"
lazy val scalajsLibraryV = "1.23.0"
lazy val mapperV         = "1.1.0"
lazy val scalatestV      = "3.2.19"

/** Scala EE UI with its islands and with the two openings, 1.3.0-SNAPSHOT. */
lazy val uiCommit = "3935862f24df850e9941b49a5b62ae7d3262a0b8"
def ui(module: String): ProjectRef = ProjectRef(uri(s"https://github.com/anjunar/scala-ee-ui.git#$uiCommit"), module)

// Reflection's api and runtime have to be of one release on every class path (its check F1).
ThisBuild / dependencyOverrides ++= Seq(
  "com.anjunar" %% "scala-ee-reflection-api"     % reflectionV,
  "com.anjunar" %% "scala-ee-reflection-runtime" % reflectionV
)

lazy val notPublished = Seq(publish / skip := true)

/** The browser's program (16.4). */
lazy val remoteClient = project
  .in(file("remote-client"))
  // For the constants of EventRule and Watch, which the compiler writes into the program: nothing of the module is linked.
  .dependsOn(ui("browserJS") % Provided)
  .enablePlugins(ScalaJSPlugin)
  .settings(
    name := "scala-ee-remote-client",
    notPublished,
    libraryDependencies += "org.scala-js" %% "scalajs-dom" % scalajsDomV,
    scalaJSUseMainModuleInitializer := true,
    // 11 KB compressed instead of 17 or more. Scala.js gives the Closure compiler up some day; whatever minifies then can stand here.
    Compile / fullLinkJS / scalaJSLinkerConfig ~= closureCompiled
  )
@scala.annotation.nowarn("cat=deprecation")
def closureCompiled(config: org.scalajs.linker.interface.StandardConfig): org.scalajs.linker.interface.StandardConfig =
  config.withClosureCompiler(true)

/** Scala EE UI's probe for Tier 1, compiled with the tests here: the module that has it brings Scala EE UI's own `remote`
  * along, another design with the same package and the same names of classes as this one.
  */
def tier1Probe(sources: File): Seq[File] =
  Seq("browser/conformance/BrowserProbe.scala", "ssr/conformance/StringProbe.scala").map(sources / "main" / "scala" / "com" / "anjunar" / "scalaee" / "ui" / _)

/** Both rows of `remote`: the same sources, and the browser's program as one of them, a string that every platform has
  * without reading a file.
  */
def remoteRow(platform: String): Seq[Setting[?]] = Def.settings(
  name            := "scala-ee-remote",
  notPublished,
  // The endpoint's callbacks are found through its description, as the container's beans are.
  reflectionScope := ReflectionScope.Annotated,
  Compile / unmanagedSourceDirectories := Seq("scala", platform).map((ThisBuild / baseDirectory).value / "remote" / "src" / "main" / _),
  Test / unmanagedSourceDirectories    := Seq("scala", platform).map((ThisBuild / baseDirectory).value / "remote" / "src" / "test" / _),
  libraryDependencies ++= Seq(
    "com.anjunar"   %% "scala-ee-websocket-api" % webSocketV,
    "org.scalatest" %% "scalatest"              % scalatestV % Test
  ),
  Test / unmanagedSources ++= tier1Probe((ui("browser-conformance") / sourceDirectory).value),
  // What the test kit knows of a browser, which depends on this module itself.
  Test / unmanagedSources += (ThisBuild / baseDirectory).value / "remote-testkit" / "src" / "main" / "scala" / "com" / "anjunar" / "scalaee" / "ui" / "remote" / "testkit" / "Mirror.scala",
  Compile / sourceGenerators += Def.task {
    val _      = (remoteClient / Compile / fullLinkJS).value
    val linked = (remoteClient / Compile / fullLinkJS / scalaJSLinkerOutputDirectory).value / "main.js"
    RemoteClientSource.generate(linked, (Compile / sourceManaged).value)
  }.taskValue
)

/** The pages (16). */
lazy val remote = project
  .in(file("remote"))
  .dependsOn(ui("ssr"), ui("browser-testkit") % Test, ui("browser-forms") % Test, ui("browser-router") % Test, ui("testkit") % Test)
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    remoteRow("scala-jvm"),
    // The browser's types on a JVM, as in Scala EE UI: class files of the Scala.js artifacts, without what they would need
    // to be linked.
    libraryDependencies ++= Seq(
      "org.scala-js" % "scalajs-dom_sjs1_3"   % scalajsDomV,
      "org.scala-js" % "scalajs-library_2.13" % scalajsLibraryV
    ).map(_.excludeAll(ExclusionRule("org.scala-lang"), ExclusionRule("org.scala-js")))
  )

/** The pages on Scala.js, for the browser tests. */
lazy val remoteJS = project
  .in(file("remote/js"))
  .dependsOn(ui("ssrJS"), ui("browser-testkitJS") % Test, ui("browser-formsJS") % Test, ui("browser-routerJS") % Test, ui("testkitJS") % Test)
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(remoteRow("scala-js"))

/** CDI in the pages (16.9). */
lazy val remoteCdi = project
  .in(file("remote-cdi"))
  .dependsOn(remote, ui("cdi"))
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name            := "scala-ee-remote-cdi",
    notPublished,
    reflectionScope := ReflectionScope.Annotated,
    libraryDependencies += "com.anjunar" %% "scala-ee-servlet-cdi" % servletV
  )

/** What was entered in a form over a model, for the page that is made again (16.12). */
lazy val remoteForms = project
  .in(file("remote-forms"))
  .dependsOn(remote, ui("forms"))
  .enablePlugins(ScalaEeReflectionPlugin)
  .settings(
    name            := "scala-ee-remote-forms",
    notPublished,
    reflectionScope := ReflectionScope.Annotated,
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-json-mapper-time" % mapperV,
      "org.scalatest" %% "scalatest"                 % scalatestV % Test
    )
  )

/** A page in a test (16.10). */
lazy val remoteTestkit = project
  .in(file("remote-testkit"))
  .dependsOn(remote)
  .settings(
    name := "scala-ee-remote-testkit",
    notPublished,
    libraryDependencies += "org.scalatest" %% "scalatest" % scalatestV % Test
  )

/** An application as one is written with Remote. */
lazy val sample = project
  .in(file("sample"))
  .dependsOn(remoteCdi, remoteForms, remoteTestkit % Test, ui("browser-router"), ui("browser-forms"), ui("browser-controls"))
  .enablePlugins(ScalaEeCdiPlugin)
  .settings(
    name            := "scala-ee-remote-sample",
    notPublished,
    reflectionScope := ReflectionScope.Annotated,
    cdiApplication  := true,
    libraryDependencies ++= Seq(
      "com.anjunar"   %% "scala-ee-websocket"           % webSocketV,
      "com.anjunar"   %% "scala-ee-cdi-runtime"         % cdiV,
      "com.anjunar"   %% "scala-ee-validation-property" % cdiV,
      "org.scalatest" %% "scalatest"                    % scalatestV % Test
    ),
    run / fork         := true,
    run / connectInput := true,
    sampleClasspath := Def.uncached {
      val converter = fileConverter.value
      val entries   = (Runtime / fullClasspath).value.map(entry => converter.toPath(entry.data).toFile.getAbsolutePath)
      IO.write((ThisBuild / baseDirectory).value / "target" / "sample.classpath", entries.mkString(java.io.File.pathSeparator))
    }
  )

lazy val sampleClasspath = taskKey[Unit]("Writes the class path of the sample's server to target/sample.classpath, for the browser tests.")

/** The pages of the Playwright suite, linked as an ES module into target/browser-tests: a page and its browser in one
  * document, with a connection in memory between them.
  */
lazy val browserTests = project
  .in(file("browser-tests"))
  .dependsOn(remoteJS, remoteClient, ui("ssrJS"), ui("browser-routerJS"), ui("browser-formsJS"))
  .enablePlugins(ScalaJSPlugin, ScalaEeReflectionPlugin)
  .settings(
    name            := "scala-ee-remote-browser-tests",
    notPublished,
    reflectionScope := ReflectionScope.Annotated,
    scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.ESModule)),
    Compile / fastLinkJS / scalaJSLinkerOutputDirectory := (ThisBuild / baseDirectory).value / "target" / "browser-tests"
  )

lazy val root = project
  .in(file("."))
  .aggregate(remote, remoteJS, remoteClient, remoteCdi, remoteForms, remoteTestkit, sample, browserTests)
  .settings(name := "scala-ee-remote-root", notPublished)
