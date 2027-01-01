package org.scalawiki.util

import org.scalawiki.{MwBot, MwBotImpl}
import sttp.capabilities.Effect
import sttp.client4.wrappers.DelegateBackend
import sttp.client4.{Backend, GenericRequest, Response, StringBody}
import sttp.model.Uri
import ua.org.wikimedia.mediawiki4s.WikiConfig
import ua.org.wikimedia.mediawiki4s.api.RetryPolicy
import ua.org.wikimedia.mediawiki4s.testkit.{ScriptedBackend, ScriptMismatch, Step}

import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration._

trait MockBotSpec {

  def host = "uk.wikipedia.org"

  /** For a bot over scripted answers: quick, and, since it never logs in, writing anonymously. */
  def testConfig(config: WikiConfig): WikiConfig = config.copy(
    maxLag = None,
    writeInterval = 0.seconds,
    retry = RetryPolicy(maxAttempts = 2, initialDelay = 1.milli),
    anonymousWrites = true
  )

  /** A bot that expects exactly these requests, in this order, at `https://{host}{path}`. */
  def getBot(httpStubs: HttpStub*): MwBot = {
    val scripted = ScriptedBackend.future(httpStubs.map(_.step)*)
    val addresses = httpStubs.map(stub => s"https://$host${stub.path}")
    new MwBotImpl(host, new AddressCheck(scripted, addresses), testConfig)
  }

  /** A bot that expects exactly these requests, each once, in any order: for requests that run side
    * by side, which nothing puts in order.
    */
  def getBotAnyOrder(httpStubs: HttpStub*): MwBot =
    new MwBotImpl(host, new AnyOrder(httpStubs), testConfig)

  /** A bot and the backend that answers its requests from the script. */
  def scriptedBot(configure: WikiConfig => WikiConfig = testConfig)(
      steps: Step*
  ): (MwBotImpl, ScriptedBackend[Future]) = {
    val backend = ScriptedBackend.future(steps*)
    (new MwBotImpl(host, backend, configure), backend)
  }

  /** Fails a request that goes to another address than the one of its number. */
  private class AddressCheck(delegate: Backend[Future], addresses: Seq[String])
      extends DelegateBackend[Future, Any](delegate)
      with Backend[Future] {

    private val sent = new AtomicInteger

    override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] = {
      val address = request.uri.toString.takeWhile(_ != '?')
      addresses.lift(sent.getAndIncrement()) match {
        case Some(expected) if expected != address =>
          Future.failed(new ScriptMismatch(s"expected $expected, sent to $address"))
        case _ => delegate.send(request)
      }
    }
  }

  /** Gives each request to the first stub left that has its parameters, which then checks it; one
    * that no stub has goes to the first left, whose message says how it differs.
    */
  private class AnyOrder(stubs: Seq[HttpStub])
      extends DelegateBackend[Future, Any](ScriptedBackend.future())
      with Backend[Future] {

    private val left = new AtomicReference(stubs)

    override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] = {
      val form = request.body match {
        case StringBody(text, _, _) => Uri.unsafeParse(s"https://$host/?$text").params.toMap
        case _                      => Map.empty
      }
      val params = request.uri.params.toMap ++ form
      def choose(from: Seq[HttpStub]): Option[HttpStub] =
        from.find(_.step.expected == params).orElse(from.headOption)

      val stub = choose(left.getAndUpdate(from => from.diff(choose(from).toSeq)))
      val one = ScriptedBackend.future(stub.map(_.step).toSeq*)
      new AddressCheck(one, stub.map(s => s"https://$host${s.path}").toSeq).send(request)
    }
  }
}
