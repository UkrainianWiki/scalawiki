package org.scalawiki.util

import java.io.{BufferedInputStream, InputStream}
import java.net.{InetAddress, ServerSocket, Socket, SocketException}
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.{Future, Promise}
import scala.util.Try

/** A local HTTP server that answers each request as told and holds the connection of one that
  * stalls until the client closes it.
  *
  * @param replies
  *   what the requests get, in this order; those after the last get `Good`
  */
class StallingServer(replies: StallingServer.Reply*) extends AutoCloseable {
  import StallingServer._

  private val socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress)
  private val count = new AtomicInteger
  private val closings = replies.map(_ => Promise[Unit]())

  val port: Int = socket.getLocalPort
  val url: String = s"http://localhost:$port/"

  def requests: Int = count.get

  /** Completes when the client has closed the connection of this request, counted from 0. */
  def closedByClient(number: Int): Future[Unit] = closings(number).future

  daemon {
    while (!socket.isClosed) {
      val connection = socket.accept()
      daemon(answer(connection))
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
    val in = new BufferedInputStream(connection.getInputStream)
    readRequest(in)
    val number = count.getAndIncrement()
    def write(text: String): Unit = {
      connection.getOutputStream.write(text.getBytes(ISO_8859_1))
      connection.getOutputStream.flush()
    }
    replies.lift(number).getOrElse(Good) match {
      case Good =>
        write(s"HTTP/1.1 200 OK\r\nContent-Length: ${Body.length}\r\n")
        write(s"Connection: close\r\n\r\n$Body")
        connection.close()
      case stall =>
        if (stall == StallInBody)
          write(s"HTTP/1.1 200 OK\r\nContent-Length: ${Body.length}\r\n\r\n${Body.head}")
        Try(in.read()) // ends when the client closes the connection, in order or by a reset
        closings(number).trySuccess(())
        connection.close()
    }
  }

  private def readRequest(in: InputStream): Unit = {
    val head = new StringBuilder
    while (!head.endsWith("\r\n\r\n")) head.append(in.read().toChar)
    val length = "(?i)content-length: (\\d+)".r.findFirstMatchIn(head).fold(0)(_.group(1).toInt)
    in.readNBytes(length)
  }

  override def close(): Unit = socket.close()
}

object StallingServer {
  sealed trait Reply
  case object Good extends Reply
  case object StallBeforeHead extends Reply
  case object StallInBody extends Reply

  val Body = """{"ok":1}"""
}
