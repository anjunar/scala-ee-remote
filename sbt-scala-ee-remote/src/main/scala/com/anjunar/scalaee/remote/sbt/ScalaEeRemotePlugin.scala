package com.anjunar.scalaee.remote.sbt

import sbt.*
import sbt.Keys.*

/** `remoteCheck` for an application whose pages run on the server (docs/ARCHITECTURE.md 8.2): it looks for what the compiler
  * lets through and a server cannot run, and for what all users would share. The module with the server enables it:
  *
  * {{{
  * lazy val server = project.enablePlugins(ScalaEeRemotePlugin)
  * }}}
  *
  * It reads the class files of the module and of the modules of the build it depends on, not of its libraries.
  */
object ScalaEeRemotePlugin extends AutoPlugin:

  override def trigger = noTrigger

  object autoImport:
    val remoteCheck        = taskKey[Unit]("Looks for code that a page on the server cannot run, and for state that all its users would share.")
    val remoteCheckAllowed = settingKey[Seq[RemoteAllowed]]("What remoteCheck finds and is right where it is, each with its reason.")
    val remoteCheckOn      = settingKey[Set[String]]("The tasks that run remoteCheck before: test, package and run if nobody says otherwise.")

    type RemoteAllowed = com.anjunar.scalaee.remote.sbt.RemoteAllowed
    val RemoteAllowed = com.anjunar.scalaee.remote.sbt.RemoteAllowed

  import autoImport.*

  override def projectSettings: Seq[Setting[?]] = Seq(
    remoteCheckAllowed := Nil,
    remoteCheckOn      := Set("test", "package", "run"),
    remoteCheck := Def.uncached {
      val converter        = fileConverter.value
      val libraries        = (Runtime / externalDependencyClasspath).value.map(_.data.id).toSet
      val own              = (Runtime / fullClasspath).value.map(_.data).filterNot(entry => libraries(entry.id)).distinctBy(_.id)
      val (count, all)     = RemoteScan.in(own.map(converter.toPath))
      val (found, useless) = RemoteScan.judge(all, remoteCheckAllowed.value)
      val problems         =
        found.map(finding => s"${finding.place}: ${finding.text}") ++
          useless.map(one => s"remoteCheckAllowed: nothing in ${one.in} has or uses ${one.what} any more.")
      // All in the message: `sbt dev` shows that over the page.
      if problems.nonEmpty then
        throw new MessageOnlyException((s"${name.value} is not for a server as it is. What is right nevertheless, remoteCheckAllowed takes." +: problems).mkString("\n  "))
      streams.value.log.info(s"remoteCheck: ${name.value} can run on the server, $count classes")
    },
    Test / test     := (Test / test).dependsOn(before("test")).evaluated,
    Test / testFull := Def.uncached((Test / testFull).dependsOn(before("test")).value),
    // Not `packageBin`, which the class path above is made of.
    Compile / Keys.`package` := Def.uncached((Compile / Keys.`package`).dependsOn(before("package")).value),
    Compile / run            := (Compile / run).dependsOn(before("run")).evaluated
  )

  private def before(task: String): Def.Initialize[Task[Unit]] = Def.taskDyn {
    if remoteCheckOn.value.contains(task) then Def.task(remoteCheck.value) else Def.task(())
  }
