package org.scalawiki.http

import org.scalawiki.MwBot
import org.scalawiki.transport.WikiConfigs
import sttp.client4._
import sttp.model.Uri

import scala.concurrent.Future
import scala.concurrent.duration._

/** An [[HttpClient]] that sends its requests, with the User-Agent, through an sttp backend. */
class HttpClientSttp(
    backend: Backend[Future] = MwBot.backend,
    userAgent: String = WikiConfigs.userAgent()
) extends HttpClient {

  private val ReadTimeout = 5.minutes

  override def get(url: String): Future[String] = send(url, asStringAlways)

  override def getBytes(url: String): Future[Array[Byte]] = send(url, asByteArrayAlways)

  private def send[T](url: String, as: ResponseAs[T]): Future[T] =
    Uri.parse(url) match {
      case Left(why)  => Future.failed(new IllegalArgumentException(s"not an address: $why"))
      case Right(uri) =>
        val request = basicRequest
          .header("User-Agent", userAgent)
          .get(uri)
          .readTimeout(ReadTimeout)
          .response(as)
        backend.monad.map(backend.send(request))(_.body)
    }
}
