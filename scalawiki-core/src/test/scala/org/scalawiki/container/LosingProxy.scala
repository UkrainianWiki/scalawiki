package org.scalawiki.container

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.{InetAddress, InetSocketAddress, URI, URLDecoder}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, Executors}
import scala.concurrent.{Future, Promise}
import scala.jdk.CollectionConverters._

/** A proxy between a bot and the wiki that passes every request on, and loses the answers to one
  * action of the API: the wiki has done what it was asked to, and the bot does not know.
  *
  * @param wikiPort
  *   the port of the wiki, on this machine
  * @param action
  *   the action whose answers are lost; with `None` the proxy only counts
  */
class LosingProxy(wikiPort: Int, action: Option[String], loss: LosingProxy.Loss = LosingProxy.Drop)
    extends AutoCloseable {
  import LosingProxy._

  private val closed = new CountDownLatch(1)
  private val seen = new ConcurrentLinkedQueue[Map[String, String]]()
  private val lost = Promise[Unit]()
  private val client = HttpClient.newHttpClient()
  private val threads = Executors.newCachedThreadPool { work =>
    val thread = new Thread(work)
    thread.setDaemon(true)
    thread
  }
  private val server =
    HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress, 0), 0)
  server.setExecutor(threads)
  server.createContext("/", exchange => pass(exchange))
  server.start()

  val port: Int = server.getAddress.getPort

  /** The parameters of the requests of an action that came here, in the order of their coming. */
  def requests(action: String): Seq[Map[String, String]] =
    seen.asScala.toSeq.filter(_.get("action").contains(action))

  /** Completes when the wiki has answered a request whose answer is then lost. */
  def answerLost: Future[Unit] = lost.future

  private def pass(exchange: HttpExchange): Unit =
    try {
      val body = exchange.getRequestBody.readAllBytes()
      val isForm = Option(exchange.getRequestHeaders.getFirst("Content-Type"))
        .exists(_.startsWith("application/x-www-form-urlencoded"))
      val form = if (isForm) new String(body, ISO_8859_1) else ""
      val params = parse(exchange.getRequestURI.getRawQuery) ++ parse(form)
      seen.add(params)

      val answer = forward(exchange, body)
      if (action.exists(params.get("action").contains)) {
        lost.trySuccess(())
        if (loss == Withhold) closed.await()
      } else {
        answer.headers.map.asScala.foreach { case (name, values) =>
          if (!OwnHeaders(name.toLowerCase))
            values.asScala.foreach(exchange.getResponseHeaders.add(name, _))
        }
        exchange.sendResponseHeaders(
          answer.statusCode,
          if (answer.body.isEmpty) -1 else answer.body.length
        )
        exchange.getResponseBody.write(answer.body)
      }
    } finally exchange.close() // without an answer this closes the connection

  private def forward(exchange: HttpExchange, body: Array[Byte]): HttpResponse[Array[Byte]] = {
    val address = URI.create(s"http://localhost:$wikiPort${exchange.getRequestURI}")
    val request = HttpRequest
      .newBuilder(address)
      .method(exchange.getRequestMethod, HttpRequest.BodyPublishers.ofByteArray(body))
    exchange.getRequestHeaders.asScala.foreach { case (name, values) =>
      if (!OwnHeaders(name.toLowerCase)) values.asScala.foreach(request.header(name, _))
    }
    client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
  }

  override def close(): Unit = {
    closed.countDown()
    server.stop(0)
    threads.shutdownNow()
    ()
  }
}

object LosingProxy {
  sealed trait Loss

  /** The connection is closed without an answer. */
  case object Drop extends Loss

  /** Nothing comes, and the connection stays open. */
  case object Withhold extends Loss

  /** Those that each of the two connections has for itself. */
  private val OwnHeaders = Set(
    "host",
    "connection",
    "content-length",
    "transfer-encoding",
    "upgrade",
    "http2-settings",
    "keep-alive",
    "date"
  )

  private def parse(form: String): Map[String, String] =
    Option(form).toSeq
      .flatMap(_.split('&'))
      .map(_.split("=", 2))
      .collect { case Array(name, value) => name -> URLDecoder.decode(value, UTF_8) }
      .toMap
}
