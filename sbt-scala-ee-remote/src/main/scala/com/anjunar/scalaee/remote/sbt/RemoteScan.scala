package com.anjunar.scalaee.remote.sbt

import java.nio.file.{Files, Path}
import java.util.zip.ZipFile

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Something that `remoteCheck` found and that is right where it is.
  *
  * @param in
  *   the class, as the check names it: `shop.Prices`
  * @param what
  *   the variable, or the member that is called, as the check names it; `org.scalajs.dom` stands for everything in there
  * @param because
  *   why it is right, for whoever reads the build
  */
final case class RemoteAllowed(in: String, what: String, because: String)

/** One thing that cannot be, or not for more than one user. */
private[sbt] final case class RemoteFinding(in: String, what: String, place: String, text: String)

/** Looks for what a page on a server must not have (docs/ARCHITECTURE.md 8.2), in the class files of its application:
  *
  *   - a call of the browser's interfaces. They compile for the JVM as well, and fail when a user comes there.
  *   - what a page asks of the browser's event when that has long gone on.
  *   - a variable, a reactive value or a collection in an `object`. In a browser that belongs to one user, on a server to
  *     all of them at once.
  */
private[sbt] object RemoteScan:

  private val browser: Seq[(String, String)] = Seq(
    "org/scalajs/dom/"  -> "there is no document on the server",
    "scala/scalajs/js/" -> "there is no JavaScript on the server",
    "scala/scalajs/runtime/" -> "there is no JavaScript on the server"
  )

  private val event   = "com/anjunar/scalaee/ui/browser/UiEvent"
  private val members = Map(
    (event, "preventDefault") -> "the browser has gone on before the page hears of the event; say it with the listener, `on(\"…\", EventRule.prevent)`",
    (event, "raw")            -> "the event is no browser's; UiEvent has what a page may know of it",
    ("com/anjunar/scalaee/ui/browser/HtmlNode", "underlying")    -> "the node is no browser's",
    ("com/anjunar/scalaee/ui/browser/HostElement", "underlying") -> "the node is no browser's"
  )

  private val reactive = Seq("Property", "ListProperty", "SetProperty", "MapProperty", "ReadOnly", "Observable").map("Lcom/anjunar/scalaee/property/" + _)
  private val plain    = Set("ArrayList", "LinkedList", "ArrayDeque", "HashMap", "LinkedHashMap", "TreeMap", "HashSet", "LinkedHashSet", "TreeSet", "IdentityHashMap", "BitSet")
    .map(name => s"Ljava/util/$name;")

  /** What is wrong in one class file. */
  def of(bytes: Array[Byte]): Seq[RemoteFinding] =
    val file  = ClassFileReader.read(bytes)
    val owner = readable(file.className)
    val seen  = mutable.LinkedHashMap.empty[String, RemoteFinding]
    for use <- file.uses.asScala do
      val why = browser.collectFirst { case (name, why) if use.owner.startsWith(name) => why }.orElse(members.get((use.owner, use.name)))
      why.foreach { why =>
        val member = if use.name.isEmpty || use.name == "<init>" || use.name == "MODULE$" then "" else s".${use.name}"
        val what   = readable(use.owner) + member
        if !seen.contains(what) then seen(what) = RemoteFinding(owner, what, s"${file.source}:${use.line}", s"$owner uses $what: $why.")
      }
    // Of an object that is reached first there is `X$` and then the member; one line says both.
    val calls  = seen.values.filterNot(one => seen.keysIterator.exists(other => other.startsWith(one.what + "."))).toSeq
    val shared = file.shared.asScala.toSeq.flatMap { field =>
      def found(what: String) = Some(RemoteFinding(owner, field.name, file.source, s"$what '${field.name}' of $owner belongs to all users at once, and a page to one of them; it goes into the page, or into a service that knows whose it is."))
      if !field.isFinal then found("The variable")
      else if reactive.exists(field.descriptor.startsWith) then found("The reactive value")
      else if field.descriptor.startsWith("Lscala/collection/mutable/") || plain(field.descriptor) then found("The collection")
      else None
    }
    calls ++ shared

  /** Every class file of these JARs and directories. */
  def in(classpath: Seq[Path]): (Int, Seq[RemoteFinding]) =
    var count    = 0
    val findings = mutable.ArrayBuffer.empty[RemoteFinding]
    def read(bytes: Array[Byte]): Unit =
      count += 1
      findings ++= of(bytes)
    for entry <- classpath do
      if Files.isDirectory(entry) then
        val files = Files.walk(entry)
        try files.iterator.asScala.filter(isClass).toSeq.sorted.foreach(file => read(Files.readAllBytes(file)))
        finally files.close()
      else if Files.exists(entry) then
        val zip = new ZipFile(entry.toFile)
        try zip.entries.asScala.filter(one => isClass(one.getName)).toSeq.sortBy(_.getName).foreach(one => read(zip.getInputStream(one).readAllBytes()))
        finally zip.close()
    (count, findings.toSeq.distinctBy(finding => (finding.in, finding.what)))

  private def isClass(file: Path): Boolean   = isClass(file.toString)
  private def isClass(name: String): Boolean = name.endsWith(".class") && !name.endsWith("module-info.class")

  /** The findings that nobody has allowed, and what is allowed and not there any more. */
  def judge(findings: Seq[RemoteFinding], allowed: Seq[RemoteAllowed]): (Seq[RemoteFinding], Seq[RemoteAllowed]) =
    def fits(one: RemoteAllowed, finding: RemoteFinding) = finding.in == one.in && (finding.what == one.what || finding.what.startsWith(one.what + "."))
    (findings.filterNot(finding => allowed.exists(fits(_, finding))), allowed.filterNot(one => findings.exists(fits(one, _))))

  /** `shop/Cart$Row$` as somebody reads it who has written it, and a class without a name as the one it is in. */
  private def readable(name: String): String =
    name.replace('/', '.').replace("$package", "").replaceAll("\\$\\$anon\\$\\d+", "").stripSuffix("$").replaceAll("\\$+", ".")
