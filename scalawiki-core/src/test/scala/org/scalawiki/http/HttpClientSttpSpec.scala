package org.scalawiki.http

import org.specs2.mutable.Specification
import spray.util.pimpFuture
import ua.org.wikimedia.mediawiki4s.testkit.{Reply, ScriptedBackend, Step}

import scala.concurrent.ExecutionContext.Implicits.global

class HttpClientSttpSpec extends Specification {

  private def client(steps: Step*) = {
    val backend = ScriptedBackend.future(steps*)
    (new HttpClientSttp(backend, "ExampleBot/1.0"), backend)
  }

  "HttpClientSttp" should {
    "give the body whatever the status, as text and as bytes" in {
      val (http, backend) = client(
        Step.exact()(Reply.json("Київ")),
        Step.exact()(Reply.status(404, "not here")),
        Step.exact()(Reply.status(500, "down"))
      )

      http.get("https://example.org/a").await === "Київ"
      http.get("https://example.org/b").await === "not here"
      new String(http.getBytes("https://example.org/c").await, "UTF-8") === "down"
      backend.sent.map(_.headers("user-agent")).distinct === Vector("ExampleBot/1.0")
    }

    "take an address with letters that are not encoded, and one that is" in {
      val (http, backend) = client(
        Step.exact("title" -> "Тест сторінки")(Reply.json("1")),
        Step.exact("title" -> "Тест сторінки")(Reply.json("2"))
      )
      val encoded = "%D0%A2%D0%B5%D1%81%D1%82%20%D1%81%D1%82%D0%BE%D1%80%D1%96%D0%BD%D0%BA%D0%B8"

      http.get("https://example.org/w?title=Тест сторінки").await === "1"
      http.get(s"https://example.org/w?title=$encoded").await === "2"
      backend.sent.map(_.uri).distinct must haveSize(1)
    }

    "fail on what is not an address" in {
      val (http, _) = client()
      http.get("https://example.org:port/").await must throwA[IllegalArgumentException]
    }
  }
}
