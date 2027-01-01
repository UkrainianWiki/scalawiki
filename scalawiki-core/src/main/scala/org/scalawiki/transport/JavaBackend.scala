package org.scalawiki.transport

import sttp.client4.Backend
import sttp.client4.httpclient.HttpClientFutureBackend

import java.net.http.HttpClient
import java.time.{Duration => JavaDuration}
import java.util.concurrent.ScheduledExecutorService
import scala.concurrent.duration._
import scala.concurrent.{ExecutionContext, Future}

/** The backend over the JDK's HTTP client. Its threads are daemons: they keep no process alive. */
private[scalawiki] object JavaBackend {

  private val ConnectTimeout = JavaDuration.ofSeconds(30)

  /** The client gets its own threads and not `ec`: sttp reads a body on a thread of `ec`, which
    * waits for the client to bring the rest of it, and with one processor that could be the only
    * thread there is.
    *
    * @param deadline
    *   how long one exchange may take, from its sending to the end of its body; one that takes
    *   longer is ended and fails with sttp's `TimeoutException`
    */
  def apply(deadline: FiniteDuration = 5.minutes)(implicit ec: ExecutionContext): Backend[Future] =
    withTimer(deadline, DeadlineClient.timer)

  private[transport] def withTimer(deadline: FiniteDuration, timer: ScheduledExecutorService)(
      implicit ec: ExecutionContext
  ): Backend[Future] = {
    val client = HttpClient
      .newBuilder()
      .followRedirects(HttpClient.Redirect.NEVER) // sttp follows them
      .connectTimeout(ConnectTimeout)
      .build()
    HostLimit(HttpClientFutureBackend.usingClient(new DeadlineClient(client, deadline, timer)))
  }
}
