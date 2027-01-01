package org.scalawiki.mockserver

import ch.qos.logback.classic.Level
import org.mockserver.matchers.Times
import org.mockserver.model.HttpRequest.request
import org.mockserver.model.HttpResponse.response
import org.scalawiki.util.LogLines

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

class TransportMockServerSpec extends BaseMockServerSpec {

  private val read = Map("action" -> "query", "titles" -> "Example")
  private val answer = """{"query":{"pages":[{"ns":0,"title":"Приклад"}]}}"""

  private def gzip(text: String): Array[Byte] = {
    val bytes = new ByteArrayOutputStream
    val packed = new GZIPOutputStream(bytes)
    packed.write(text.getBytes(StandardCharsets.UTF_8))
    packed.close()
    bytes.toByteArray
  }

  "the HTTP client" should {
    "read a gzipped answer" in {
      mockServer
        .when(
          request()
            .withMethod("POST")
            .withPath(apiUrl)
            .withHeader("Accept-Encoding", ".*gzip.*")
        )
        .respond(
          response()
            .withHeader("Content-Type", "application/json; charset=utf-8")
            .withHeader("Content-Encoding", "gzip")
            .withBody(gzip(answer))
        )

      await(getBot.post(read)) === answer
    }

    "ask again after a 503, and say so in the log" in {
      val posted = request().withMethod("POST").withPath(apiUrl)
      mockServer
        .when(posted, Times.exactly(1))
        .respond(response().withStatusCode(503).withBody("<html><code>down</code></html>"))
      stubOk(read, answer)

      val log = LogLines.events("ua.org.wikimedia.mediawiki4s") {
        await(getBot.post(read)) === answer
      }
      mockServer.retrieveRecordedRequests(posted).length === 2
      log.map(_.getLevel) === Seq(Level.INFO)
      log.head.getFormattedMessage must startWith("query: attempt 1 of 2 failed with HTTP 503")
    }
  }
}
