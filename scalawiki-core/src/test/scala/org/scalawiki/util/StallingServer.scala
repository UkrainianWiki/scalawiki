package org.scalawiki.util

import java.io.InputStream
import java.net.{InetAddress, ServerSocket, Socket, SocketException}
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.{Future, Promise}
import scala.util.Try

/** A local HTTP server that answers each request as told, drops its connection, or stalls: then it
  * holds the connection until the client closes it.
  *
  * @param replies
  *   what the requests get, in this order; those after the last get `Good`
  */
class StallingServer(replies: StallingServer.Reply*) extends AutoCloseable {
  import StallingServer._

  private val socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress)
  private val count = new AtomicInteger
  private val accepted = new AtomicInteger
  private val stalls = replies.map(_ => Promise[Unit]())
  private val closings = replies.map(_ => Promise[Unit]())

  val port: Int = socket.getLocalPort
  val url: String = s"http://localhost:$port/"

  def requests: Int = count.get

  /** How many connections the client has made. */
  def connections: Int = accepted.get

  /** Completes when this request, counted from 0, has got all it will get; never for a good one. */
  def stalled(number: Int): Future[Unit] = stalls.lift(number).fold(Future.never)(_.future)

  /** Completes when the client has closed the connection of this request, counted from 0. */
  def closedByClient(number: Int): Future[Unit] = closings(number).future

  daemon {
    while (!socket.isClosed) {
      val connection = socket.accept()
      accepted.incrementAndGet()
      daemon {
        try answer(connection)
        finally connection.close()
      }
    }
  }

  private def daemon(work: => Unit): Unit = {
    val thread = new Thread(() =>
      try work
      catch { case _: SocketException => () }
    )
    thread.setDaemon(true)
    thread.start()
  }

  private def answer(connection: Socket): Unit = {
    val in = connection.getInputStream
    def write(text: String): Unit = {
      connection.getOutputStream.write(text.getBytes(ISO_8859_1))
      connection.getOutputStream.flush()
    }
    while (!connection.isClosed && readRequest(in)) {
      val number = count.getAndIncrement()
      replies.lift(number).getOrElse(Good) match {
        case Good =>
          write(s"HTTP/1.1 200 OK\r\nContent-Length: ${Body.length}\r\n")
          write(s"Connection: close\r\n\r\n$Body")
          connection.close()
        case KeepOpen(body) =>
          write(s"HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body")
        case Drop =>
          connection.close()
        case stall =>
          if (stall == StallInBody)
            write(s"HTTP/1.1 200 OK\r\nContent-Length: ${Body.length}\r\n\r\n${Body.head}")
          stalls(number).trySuccess(())
          Try(in.read()) // ends when the client closes the connection, in order or by a reset
          closings(number).trySuccess(())
          connection.close()
      }
    }
  }

  /** Whether a whole request came before the end of the stream. */
  private def readRequest(in: InputStream): Boolean = {
    val head = new StringBuilder
    val whole = Iterator
      .continually(in.read())
      .takeWhile(_ != -1)
      .exists { byte =>
        head.append(byte.toChar)
        head.endsWith("\r\n\r\n")
      }
    val length = "(?i)content-length: (\\d+)".r.findFirstMatchIn(head).fold(0)(_.group(1).toInt)
    whole && in.readNBytes(length).length == length
  }

  override def close(): Unit = socket.close()
}

object StallingServer {
  sealed trait Reply
  case object Good extends Reply

  /** The body (in ASCII), on a connection that stays open for the next request. */
  final case class KeepOpen(body: String) extends Reply

  /** The connection is closed without an answer once the request is read. */
  case object Drop extends Reply
  case object StallBeforeHead extends Reply
  case object StallInBody extends Reply

  val Body = """{"ok":1}"""
}
