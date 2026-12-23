package com.anjunar.scalaee.ui.remote.testkit

import scala.annotation.tailrec
import scala.util.matching.Regex

/** The selectors of a style sheet that a test or a listener's rule needs: a tag's name, `*`, `#id`, `.class`, `[name]`,
  * `[name=value]` with `^=`, `$=`, `*=` and `~=`, and `:not(...)` of these, each below another or, with `>`, right below it, and
  * several with commas between them. Any other is refused.
  */
private[testkit] object Selector {
  import Mirror.Element

  private val Part: Regex = """([#.]?)([\w-]+)|\*|\[([\w-]+)(?:([~^$*]?=)["']?([^"'\]]*)["']?)?\]|:not\(([^()]+)\)""".r

  def matches(selector: String, element: Element): Boolean =
    selector.split(',').exists(way => holds(element, way.replace(">", " > ").trim.split("\\s+").toList.reverse))

  /** The innermost step first. */
  private def holds(element: Element, steps: List[String]): Boolean = steps match {
    case last :: ">" :: outer => isOne(element, last) && above(element).exists(holds(_, outer))
    case last :: Nil          => isOne(element, last)
    case last :: outer        => isOne(element, last) && isBelow(element, outer)
    case Nil                  => false
  }

  @tailrec private def isBelow(element: Element, steps: List[String]): Boolean = above(element) match {
    case Some(parent) => holds(parent, steps) || isBelow(parent, steps)
    case None         => false
  }

  private def above(element: Element): Option[Element] = Option(element.parent).map(_.nn)

  private def isOne(element: Element, step: String): Boolean = {
    val parts = Part.findAllMatchIn(step).toVector
    if (step.isEmpty || parts.map(_.matched).mkString != step) throw new IllegalArgumentException(s"The test kit does not know the selector '$step'.")
    parts.forall { part =>
      def group(i: Int): String = Option(part.group(i)).getOrElse("")
      if (group(6).nonEmpty) !isOne(element, group(6))
      else if (group(3).nonEmpty) element.attributes.get(group(3)).exists(isAs(_, group(4), group(5)))
      else group(1) match {
        case "#" => element.attribute("id") == group(2)
        case "." => element.attribute("class").split(' ').contains(group(2))
        case _   => part.matched == "*" || element.tag.equalsIgnoreCase(group(2))
      }
    }
  }

  private def isAs(value: String, how: String, wanted: String): Boolean = how match {
    case ""   => true
    case "="  => value == wanted
    case "^=" => wanted.nonEmpty && value.startsWith(wanted)
    case "$=" => wanted.nonEmpty && value.endsWith(wanted)
    case "*=" => wanted.nonEmpty && value.contains(wanted)
    case _    => value.split(' ').contains(wanted)
  }
}
