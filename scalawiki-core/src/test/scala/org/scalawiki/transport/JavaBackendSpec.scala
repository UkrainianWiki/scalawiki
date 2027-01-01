package org.scalawiki.transport

import org.scalawiki.MwBotImpl
import org.scalawiki.dto.Site
import org.scalawiki.http.HttpClientSttp
import org.scalawiki.util.StallingServer._
import org.scalawiki.util.{MockBotSpec, StallingServer}
import org.specs2.execute.{AsResult, Result}
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import sttp.client4.SttpClientException

import java.util.concurrent.{
  ConcurrentLinkedQueue,
  ScheduledFuture,
  ScheduledThreadPoolExecutor,
  TimeUnit
}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration._
import scala.jdk.CollectionConverters._

class JavaBackendSpec extends Specification with MockBotSpec {

  private implicit val patience: Duration = 10.seconds

  private val UserAgent = "ExampleBot/1.0"

  /** Ends the n-th exchange shortly after the server has let the n-th request stall, and no other:
    * neither a slow machine nor a slow first request can end a good one.
    */
  private class StallTimer(server: StallingServer) extends ScheduledThreadPoolExecutor(1) {
    private val set = new ConcurrentLinkedQueue[ScheduledFuture[?]]

    def alarms: Seq[ScheduledFuture[?]] = set.asScala.toSeq

    override def schedule(work: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture[?] =
      synchronized {
        val alarm = super.schedule(work, delay, unit)
        server.stalled(set.size).foreach(_ => soon(work))
        set.add(alarm)
        alarm
      }

    /** Time for the head of the answer to arrive, so that it is the body that is waited for. */
    private def soon(work: Runnable): Unit = {
      super.schedule(work, 300, TimeUnit.MILLISECONDS)
      ()
    }
  }

  private class Exchanges(val server: StallingServer, val timer: StallTimer) {
    private val backend = JavaBackend.withTimer(1.hour, timer)

    val http = new HttpClientSttp(backend, UserAgent)

    val bot =
      new MwBotImpl(Site.host("localhost", "http", Some(server.port)), backend, testConfig(_))
  }

  private def withServer[R: AsResult](replies: Reply*)(test: Exchanges => R): Result = {
    val server = new StallingServer(replies*)
    val timer = new StallTimer(server)
    try AsResult(test(new Exchanges(server, timer)))
    finally {
      timer.shutdownNow()
      server.close()
    }
  }

  "the deadline of an exchange" should {
    "be the one given" in withServer(StallInBody) { e =>
      val http = new HttpClientSttp(JavaBackend(300.millis), UserAgent)
      val error = http.get(e.server.url).failed.await
      error must beAnInstanceOf[SttpClientException.TimeoutException]
    }

    "end one whose body stalls, and close its connection" in withServer(StallInBody) { e =>
      val error = e.http.get(e.server.url).failed.await
      error must beAnInstanceOf[SttpClientException.TimeoutException]
      e.server.closedByClient(0).await === (())
    }

    "end one that gets no answer, and close its connection" in withServer(StallBeforeHead) { e =>
      val error = e.http.getBytes(e.server.url).failed.await
      error must beAnInstanceOf[SttpClientException.TimeoutException]
      e.server.closedByClient(0).await === (())
    }

    "free the permits for the next requests to the host" in
      withServer(StallInBody, StallInBody) { e =>
        val stalled = Seq.fill(WikiConfigs.MaxConcurrent)(e.http.get(e.server.url).failed)
        val next = e.http.get(e.server.url)

        Future.sequence(stalled).await must haveSize(WikiConfigs.MaxConcurrent)
        next.await === Body
      }

    "have a read sent again" in withServer(StallInBody) { e =>
      e.bot.post(Map("action" -> "query")).await === Body
      e.server.requests === 2
    }

    "have a write sent once" in withServer(StallInBody) { e =>
      val write = Map("action" -> "edit", "title" -> "Example", "token" -> "cafebabe")

      val error = e.bot.post(write).failed.await
      error must beAnInstanceOf[SttpClientException.TimeoutException]
      e.server.closedByClient(0).await
      e.server.requests === 1
    }

    "be called off when the exchange is over" in withServer() { e =>
      e.http.get(e.server.url).await === Body
      e.timer.alarms.map(_.isCancelled) === Seq(true)
    }
  }
}
