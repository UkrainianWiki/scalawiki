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

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration._

class JavaBackendSpec extends Specification with MockBotSpec {

  private implicit val patience: Duration = 10.seconds

  private val Deadline = 300.millis

  private def withServer[R: AsResult](replies: Reply*)(test: StallingServer => R): Result = {
    val server = new StallingServer(replies*)
    try AsResult(test(server))
    finally server.close()
  }

  private def client = new HttpClientSttp(JavaBackend(Deadline), "ExampleBot/1.0")

  private def bot(server: StallingServer) =
    new MwBotImpl(
      Site.host("localhost", "http", Some(server.port)),
      JavaBackend(Deadline),
      testConfig(_)
    )

  "the deadline of an exchange" should {
    "end one whose body stalls, and close its connection" in withServer(StallInBody) { server =>
      val error = client.get(server.url).failed.await
      error must beAnInstanceOf[SttpClientException.TimeoutException]
      server.closedByClient(0).await === (())
    }

    "end one that gets no answer, and close its connection" in
      withServer(StallBeforeHead) { server =>
        val error = client.getBytes(server.url).failed.await
        error must beAnInstanceOf[SttpClientException.TimeoutException]
        server.closedByClient(0).await === (())
      }

    "free the permits for the next requests to the host" in
      withServer(StallInBody, StallInBody) { server =>
        val http = client
        val stalled = Seq.fill(WikiConfigs.MaxConcurrent)(http.get(server.url).failed)
        val next = http.get(server.url)

        Future.sequence(stalled).await must haveSize(WikiConfigs.MaxConcurrent)
        next.await === Body
      }

    "have a read sent again" in withServer(StallInBody) { server =>
      bot(server).post(Map("action" -> "query")).await === Body
      server.requests === 2
    }

    "have a write sent once" in withServer(StallInBody) { server =>
      val write = Map("action" -> "edit", "title" -> "Example", "token" -> "cafebabe")

      val error = bot(server).post(write).failed.await
      error must beAnInstanceOf[SttpClientException.TimeoutException]
      server.closedByClient(0).await
      server.requests === 1
    }

    "leave an exchange alone that is over" in withServer() { server =>
      val http = client
      http.get(server.url).await === Body
      http.get(server.url).await === Body
    }
  }
}
