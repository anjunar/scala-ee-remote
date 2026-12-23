package counter

import com.anjunar.scalaee.remote.testkit.RemoteTestKit

/** Uses the page as its user does, without a browser. */
class CounterSuite extends munit.FunSuite:

  test("it counts, and goes on after a restart of the server"):
    val page = RemoteTestKit.open(new Counter)
    page.button("One more").click()
    page.button("One more").click()
    assertEquals(page.one(".count").text, "2")
    page.resume()
    page.button("One more").click()
    assertEquals(page.one(".count").text, "3")
    page.button("From the beginning").click()
    assertEquals(page.one(".count").text, "0")
    page.close()
