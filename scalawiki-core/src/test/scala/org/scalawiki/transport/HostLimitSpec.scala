package org.scalawiki.transport

import org.scalawiki.MwBotImpl
import org.scalawiki.util.MockBotSpec
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import sttp.capabilities.Effect
import sttp.client4.testing.BackendStub
import sttp.client4.wrappers.DelegateBackend
import sttp.client4.{Backend, GenericRequest, basicRequest}
import sttp.model.Uri

import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.jdk.CollectionConverters._

class HostLimitSpec extends Specification with MockBotSpec {

  /** Keeps every answer back until it is released; `arrived` has the requests so far. */
  private class Held {
    private val arrivals = new ConcurrentLinkedQueue[(String, Promise[Unit])]()

    private val answering = BackendStub.asynchronousFuture.whenAnyRequest.thenRespondAdjust("{}")

    /** Notes a request on the caller's thread: what was sent is there when `send` returns. */
    val backend: Backend[Future] =
      new DelegateBackend[Future, Any](answering) with Backend[Future] {
        override def send[T](request: GenericRequest[T, Any & Effect[Future]]) = {
          val release = Promise[Unit]()
          arrivals.add(request.uri.toString -> release)
          release.future.flatMap(_ => answering.send(request))
        }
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

    "free the permit of a request that fails, or that cannot be sent" in {
      val answers = Iterator[() => Future[String]](
        () => Future.failed(new IOException("lost")),
        () => throw new IOException("not sent"),
        () => Future.failed(new IOException("lost")),
        () => Future.successful("{}")
      )
      val limited = HostLimit(new DelegateBackend[Future, Any](BackendStub.asynchronousFuture)
        with Backend[Future] {
        override def send[T](request: GenericRequest[T, Any & Effect[Future]]) =
          synchronized(answers.next())().flatMap { body =>
            BackendStub.asynchronousFuture.whenAnyRequest.thenRespondAdjust(body).send(request)
          }
      })

      val requests = (1 to 4).map(n => get(limited, s"https://a.example.org/$n"))
      requests.init.map(_.failed.await.getMessage) must contain("not sent")
      requests.last.await === "{}"
    }

    "not limit a backend twice" in {
      val limited = HostLimit(new Held().backend)
      HostLimit(limited) must beTheSameAs(limited)
    }
  }
}
