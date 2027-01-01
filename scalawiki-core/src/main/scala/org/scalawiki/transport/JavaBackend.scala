package org.scalawiki.transport

import sttp.client4.Backend
import sttp.client4.httpclient.HttpClientFutureBackend

import java.net.http.HttpClient
import java.time.Duration
import scala.concurrent.{ExecutionContext, Future}

/** The backend over the JDK's HTTP client. Its threads are daemons: they keep no process alive. */
private[scalawiki] object JavaBackend {

  private val ConnectTimeout = Duration.ofSeconds(30)

  /** The client gets its own threads and not `ec`: sttp reads a body on a thread of `ec`, which
    * waits for the client to bring the rest of it, and with one processor that could be the only
    * thread there is.
    */
  def apply()(implicit ec: ExecutionContext): Backend[Future] = {
    val client = HttpClient
      .newBuilder()
      .followRedirects(HttpClient.Redirect.NEVER) // sttp follows them
      .connectTimeout(ConnectTimeout)
      .build()
    HostLimit(HttpClientFutureBackend.usingClient(client))
  }
}
