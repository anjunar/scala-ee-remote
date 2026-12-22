package com.anjunar.scalaee.remote.internal

/** The little HTML and JSON that is written here by hand. */
private[remote] object Markup {

  /** A text or an attribute's value in HTML. */
  def escape(text: String): String =
    text.flatMap {
      case '&'   => "&amp;"
      case '<'   => "&lt;"
      case '>'   => "&gt;"
      case '"'   => "&quot;"
      case '\''  => "&#39;"
      case other => other.toString
    }

  /** An object whose values are texts, numbers or such objects. */
  def json(values: (String, String | Int | Map[String, String])*): String =
    values.map { case (name, value) =>
      s"${quote(name)}:" + (value match {
        case text: String => quote(text)
        case number: Int  => number.toString
        case texts: Map[?, ?] => texts.asInstanceOf[Map[String, String]].map { case (name, text) => s"${quote(name)}:${quote(text)}" }.mkString("{", ",", "}")
      })
    }.mkString("{", ",", "}")

  private def quote(text: String): String =
    text.flatMap {
      case '"'                              => "\\\""
      case '\\'                             => "\\\\"
      case other if other < ' ' || other == '<' || other > '~' => f"\\u${other.toInt}%04x"
      case other                            => other.toString
    }.mkString("\"", "", "\"")
}
