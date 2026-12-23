package com.anjunar.scalaee.ui.remote

import com.anjunar.scalaee.ui.html.HeadEntry

/** The program that shows a remote page in the browser (docs/ARCHITECTURE.md 16.4). It is the same for every application
  * and ready made: an application that uses it has nothing to compile for the browser. The server sends [[source]] as
  * `text/javascript; charset=utf-8` at an address of its choice, for which [[fileName]] is made: it changes with the
  * program, so that a browser may keep the file for good. The page names it in its head:
  *
  * {{{
  * head.bind(RemoteClient.script(src = s"/${RemoteClient.fileName}", socket = "/ui"))
  * }}}
  */
object RemoteClient {

  /** The program: about 15 KB on its way, compressed. */
  def source: String = RemoteClientSource.parts.mkString

  /** `scala-ee-ui-remote-<hash>.js`, where the hash is the program's. */
  def fileName: String = s"scala-ee-ui-remote-${RemoteClientSource.hash}.js"

  /** The head's entry for the program at `src`, which connects to the [[RemoteEndpoint]] at the path `socket`, at once or
    * when its user is there. [[RemoteUi.waking]] answers what is good for whom.
    */
  def script(src: String, socket: String, waking: Waking = Waking.AtOnce): HeadEntry =
    HeadEntry.script("ui-remote", src, (("defer" -> "") +: how(socket, waking))*)

  /** The same with the program in the page: nothing to serve, for some kilobytes more in every page. A content security
    * policy has to allow it.
    */
  def inline(socket: String, waking: Waking = Waking.AtOnce): HeadEntry =
    HeadEntry("ui-remote", "script", how(socket, waking), Some(source), rawText = true)

  private def how(socket: String, waking: Waking): Seq[(String, String)] =
    Seq("data-socket" -> socket, "data-wake" -> waking.name).filter(_._2.nonEmpty)
}
