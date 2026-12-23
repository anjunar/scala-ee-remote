package com.anjunar.scalaee.remote

/** When a page whose document a browser shows comes alive (docs/ARCHITECTURE.md 4.6). Until then the server has nothing of
  * it, and the user can read it and follow its links. What they do in it before the page is there it gets when it is.
  */
enum Waking {

  /** As soon as the document is there. */
  case AtOnce

  /** With the first sign of a human: the pointer moves, a finger is on the screen, something is scrolled or a key pressed. */
  case OnSign

  /** When the user is about to do something that the page has to answer: what they touch listens, or they enter something. */
  case OnTouch

  /** Not at all. */
  case Never
}

object Waking {

  /** At once for who is signed in, never for a program that says it is one, and with the first sign for everybody else. */
  def byVisitor(page: PageRequest): Waking =
    if (page.user.nonEmpty) AtOnce
    else if (isCrawler(page)) Never
    else OnSign

  /** Whether whoever asks for the page says that they are a program that reads pages: a search engine, or a messenger that
    * shows what a link leads to. It is a stranger's word, which nobody has to give.
    */
  def isCrawler(page: PageRequest): Boolean = {
    val name = page.http.getHeader("User-Agent").getOrElse("").toLowerCase
    Crawlers.exists(name.contains)
  }

  private val Crawlers = Seq("bot", "crawl", "spider", "slurp", "facebookexternalhit", "embedly", "whatsapp", "preview", "mediapartners-google", "google-inspectiontool")
}
