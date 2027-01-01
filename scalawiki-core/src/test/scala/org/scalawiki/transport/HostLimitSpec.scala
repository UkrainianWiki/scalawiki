package org.scalawiki.transport

import org.scalawiki.MwBotImpl
import org.scalawiki.util.MockBotSpec
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import sttp.client4.testing.BackendStub
import sttp.client4.testing.ResponseStub
import sttp.client4.{Backend, basicRequest}
import sttp.model.Uri

import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.jdk.CollectionConverters._

class HostLimitSpec extends Specification with MockBotSpec {

  /** Keeps every answer back until it is released; `arrived` has the requests so far. */
  private class Held {
    private val arrivals = new ConcurrentLinkedQueue[(String, Promise[Unit])]()

    val backend: Backend[Future] =
      BackendStub.asynchronousFuture.whenAnyRequest.thenRespondF { request =>
        val release = Promise[Unit]()
        arrivals.add(request.uri.toString -> release)
        release.future.map(_ => ResponseStub.adjust("{}"))
      }

    def arrived: Seq[String] = arrivals.asScala.toSeq.map(_._1)

    def release(): Unit = arrivals.asScala.foreach(_._2.trySuccess(()))
  }

  private def get(backend: Backend[Future], uri: String): Future[String] =
    basicRequest.get(Uri.unsafeParse(uri)).response(sttp.client4.asStringAlways)
      .send(backend).map(_.body)

  "HostLimit" should {
    "send two requests at a time to a host, whatever the others do" in {
      val held = new Held
      val limited = HostLimit(held.backend)
      val answers = Seq("a/1", "a/2", "a/3", "a/4", "b/1").map { path =>
        get(limited, s"https://${path.replace("/", ".example.org/")}")
      }

      held.arrived must contain(
        exactly(
          "https://a.example.org/1",
          "https://a.example.org/2",
          "https://b.example.org/1"
        )
      )
      held.release()
      held.arrived.contains("https://a.example.org/3") must beTrue.eventually
      held.arrived must haveSize[Seq[String]](5).eventually
      held.release()
      Future.sequence(answers).await must haveSize(5)
    }

    "count a bot's page texts and its requests to the API together" in {
      val held = new Held
      val bot = new MwBotImpl(host, held.backend, testConfig)
      val texts = Seq(bot.pageText("A"), bot.pageText("B"))
      val answer = bot.post(Map("action" -> "query"))

      held.arrived must haveSize[Seq[String]](2).eventually
      held.arrived must contain(contain("/index.php")).forall
      held.release()
      held.arrived must haveSize[Seq[String]](3).eventually
      held.release()
      answer.await === "{}"
      Future.sequence(texts).await === Seq("{}", "{}")
    }

    "not limit a backend twice" in {
      val limited = HostLimit(new Held().backend)
      HostLimit(limited) must beTheSameAs(limited)
    }
  }
}
