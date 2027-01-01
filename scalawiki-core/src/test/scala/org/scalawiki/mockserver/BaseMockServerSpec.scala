package org.scalawiki.mockserver

import org.mockserver.model.HttpRequest.request
import org.mockserver.model.HttpResponse.response
import org.mockserver.model.Parameter
import org.mockserver.model.ParameterBody.params
import org.mockserver.model.Header.header
import com.google.common.net.MediaType
import com.google.common.net.HttpHeaders.CONTENT_TYPE
import org.scalawiki.dto.Site
import org.scalawiki.{MwBot, MwBotImpl}
import org.specs2.mutable.Specification
import ua.org.wikimedia.mediawiki4s.WikiConfig
import ua.org.wikimedia.mediawiki4s.api.RetryPolicy

import scala.jdk.CollectionConverters._
import scala.concurrent.duration._
import scala.concurrent.{Await, Future}

class BaseMockServerSpec extends Specification with StubServer {

  sequential

  val apiUrl = "/w/api.php"

  /** A bot of its own for each call, over the real HTTP client; it does not log in by itself: the
    * environment's account would be sent to the mock server.
    */
  def getBot: MwBot =
    new MwBotImpl(Site.host(Host, Protocol, Some(Port)), configure = quickRetry)

  private def quickRetry(config: WikiConfig): WikiConfig =
    config.copy(retry = RetryPolicy(maxAttempts = 2, initialDelay = 1.milli))

  def login(wiki: MwBot, username: String, passwd: String): String =
    await(wiki.login(username, passwd))

  def await[T](future: Future[T]): T = Await.result(future, 1.minute)

  def stubResponse(path: String, code: Int, body: String) = {
    mockServer
      .when(
        request()
          .withMethod("POST")
          .withPath(path)
      )
      .respond(
        response()
          .withStatusCode(code)
          .withHeaders(
            header(CONTENT_TYPE, MediaType.JSON_UTF_8.toString)
          )
          .withBody(body)
      )
  }

  def stubOk(parameters: Map[String, String], body: String): Unit =
    stubResponse(parameters, 200, body)

  def stubResponse(
      parameters: Map[String, String],
      code: Int,
      body: String
  ): Unit = {
    mockServer
      .when(
        request()
          .withMethod("POST")
          .withPath(apiUrl)
          .withBody(
            params(
              parameters
                .map { case (name, value) => new Parameter(name, value) }
                .toBuffer
                .asJava
            )
          )
      )
      .respond(
        response()
          .withStatusCode(code)
          .withHeaders(
            header(CONTENT_TYPE, MediaType.JSON_UTF_8.toString)
          )
          .withBody(body)
      )
  }

  /** Answers a GET with these parameters in its query. */
  def stubGet(parameters: Map[String, String], body: String): Unit =
    mockServer
      .when(
        parameters.foldLeft(request().withMethod("GET").withPath(apiUrl)) {
          case (expected, (name, value)) => expected.withQueryStringParameter(name, value)
        }
      )
      .respond(
        response()
          .withHeaders(header(CONTENT_TYPE, MediaType.JSON_UTF_8.toString))
          .withBody(body)
      )
}
