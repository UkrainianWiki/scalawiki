package org.scalawiki.util

import org.specs2.mutable.Specification

import java.net.{InetAddress, Socket}

class StallingServerSpec extends Specification {

  "StallingServer" should {
    "close the connection of a client that leaves before its request is whole" in {
      val server = new StallingServer()
      val client = new Socket(InetAddress.getLoopbackAddress, server.port)
      try {
        client.setSoTimeout(1000)
        client.getOutputStream.write("GET / HTTP/1.1\r\n".getBytes("UTF-8"))
        client.shutdownOutput()

        client.getInputStream.read() === -1
        server.requests === 0
      } finally {
        client.close()
        server.close()
      }
    }
  }
}
