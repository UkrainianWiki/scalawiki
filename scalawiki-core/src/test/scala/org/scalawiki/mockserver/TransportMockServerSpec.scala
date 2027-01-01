package org.scalawiki.mockserver

import org.mockserver.matchers.Times
import org.mockserver.model.HttpRequest.request
import org.mockserver.model.HttpResponse.response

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

    "ask again after a 503" in {
      val posted = request().withMethod("POST").withPath(apiUrl)
      mockServer
        .when(posted, Times.exactly(1))
        .respond(response().withStatusCode(503).withBody("<html><code>down</code></html>"))
      stubOk(read, answer)

      await(getBot.post(read)) === answer
      mockServer.retrieveRecordedRequests(posted).length === 2
    }
  }
}
