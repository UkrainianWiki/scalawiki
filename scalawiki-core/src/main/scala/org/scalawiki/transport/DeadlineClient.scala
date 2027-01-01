package org.scalawiki.transport

import java.io.{FilterInputStream, IOException, InputStream}
import java.net.http.HttpResponse.{BodyHandler, BodySubscribers, PushPromiseHandler}
import java.net.http.{HttpClient, HttpRequest, HttpResponse, HttpTimeoutException}
import java.net.{Authenticator, CookieHandler, ProxySelector}
import java.util.Optional
import java.util.concurrent.{
  CompletableFuture,
  Executor,
  ScheduledExecutorService,
  ScheduledFuture,
  ScheduledThreadPoolExecutor,
  TimeUnit
}
import java.time.Duration
import javax.net.ssl.{SSLContext, SSLParameters}
import scala.concurrent.duration.FiniteDuration

/** The JDK's client with a deadline on a whole exchange, its body included. A request's own timeout
  * ends when the head of the answer is there, so a body that stalls would be waited for for ever.
  *
  * At the deadline the exchange is cancelled and its body closed, which closes the connection
  * (HTTP/1.1) or resets the stream (HTTP/2), and wakes a thread that reads the body; what waits for
  * either gets an `HttpTimeoutException`. Only `sendAsync` is there, with a body given as an
  * `InputStream`, as sttp uses it; that is enough for its `HttpClientFutureBackend`.
  */
private[transport] final class DeadlineClient(
    delegate: HttpClient,
    deadline: FiniteDuration,
    timer: ScheduledExecutorService = DeadlineClient.timer
) extends HttpClient {
  import DeadlineClient._

  override def sendAsync[T](
      request: HttpRequest,
      handler: BodyHandler[T]
  ): CompletableFuture[HttpResponse[T]] = sendAsync(request, handler, null)

  override def sendAsync[T](
      request: HttpRequest,
      handler: BodyHandler[T],
      pushPromise: PushPromiseHandler[T]
  ): CompletableFuture[HttpResponse[T]] = {
    val exchange = new Exchange[T](deadline, timer)
    exchange.start(delegate.sendAsync(request, exchange.watching(handler), pushPromise))
  }

  override def send[T](request: HttpRequest, handler: BodyHandler[T]): HttpResponse[T] =
    throw new UnsupportedOperationException("send: only sendAsync has a deadline")

  override def cookieHandler: Optional[CookieHandler] = delegate.cookieHandler
  override def connectTimeout: Optional[Duration] = delegate.connectTimeout
  override def followRedirects: HttpClient.Redirect = delegate.followRedirects
  override def proxy: Optional[ProxySelector] = delegate.proxy
  override def sslContext: SSLContext = delegate.sslContext
  override def sslParameters: SSLParameters = delegate.sslParameters
  override def authenticator: Optional[Authenticator] = delegate.authenticator
  override def version: HttpClient.Version = delegate.version
  override def executor: Optional[Executor] = delegate.executor
}

private[transport] object DeadlineClient {

  /** Ends the exchanges of every client that is given no timer of its own. */
  val timer: ScheduledExecutorService = {
    val executor = new ScheduledThreadPoolExecutor(
      1,
      (work: Runnable) => {
        val thread = new Thread(work, "http-deadline")
        thread.setDaemon(true)
        thread
      }
    )
    executor.setRemoveOnCancelPolicy(true)
    executor
  }

  private final class Exchange[T](deadline: FiniteDuration, timer: ScheduledExecutorService) {

    /** What the caller waits for: unlike the client's own future it can fail with our error. */
    private val result = new CompletableFuture[HttpResponse[T]]

    @volatile private var expired = false
    @volatile private var sent: CompletableFuture[HttpResponse[T]] = null
    @volatile private var body: InputStream = null
    private var alarm: ScheduledFuture[?] = null

    def start(sending: CompletableFuture[HttpResponse[T]]): CompletableFuture[HttpResponse[T]] = {
      sent = sending
      synchronized {
        if (!finished) alarm = timer.schedule(
          (() => expire()): Runnable,
          deadline.toNanos,
          TimeUnit.NANOSECONDS
        )
      }
      sending.whenComplete { (response, error) =>
        if (error == null) result.complete(response)
        else {
          finish()
          result.completeExceptionally(error)
        }
      }
      result.whenComplete((_, _) => if (result.isCancelled) { finish(); sending.cancel(true) })
      result
    }

    def watching(handler: BodyHandler[T]): BodyHandler[T] = info =>
      BodySubscribers.mapping[T, T](
        handler.apply(info),
        {
          case stream: InputStream => watched(stream).asInstanceOf[T]
          case other               => other
        }
      )

    private def watched(stream: InputStream): InputStream = {
      body = stream
      if (expired) stream.close()
      new FilterInputStream(stream) {
        override def read(): Int = ended(reading(stream.read()))
        override def read(bytes: Array[Byte], from: Int, length: Int): Int =
          ended(reading(stream.read(bytes, from, length)))
        override def close(): Unit = {
          finish()
          stream.close()
        }
      }
    }

    private def ended(count: Int): Int = {
      if (count < 0) finish()
      count
    }

    /** A closed stream says only that it is closed. */
    private def reading[A](read: => A): A =
      try read
      catch { case e: IOException => throw (if (expired) timeout(e) else e) }

    private var finished = false

    private def finish(): Unit = synchronized {
      finished = true
      if (alarm != null) alarm.cancel(false)
    }

    private def expire(): Unit = {
      val late = synchronized { expired = !finished; expired }
      if (late) {
        result.completeExceptionally(timeout(null))
        sent.cancel(true)
        val stream = body
        if (stream != null) stream.close()
      }
    }

    private def timeout(cause: Throwable): HttpTimeoutException = {
      val error = new HttpTimeoutException(s"no whole answer within $deadline")
      if (cause != null) error.initCause(cause)
      error
    }
  }
}
