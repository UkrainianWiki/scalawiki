package org.scalawiki.copyvio

import org.scalawiki.http.HttpClient
import org.specs2.mutable.Specification
import org.scalawiki.util.TestUtils._

import scala.concurrent.Future

class CopyvioSpec extends Specification {

  private val noRequests = new HttpClient {
    private def refused = Future.failed(new IllegalStateException("no request is expected"))
    override def get(url: String): Future[String] = refused
    override def getBytes(url: String): Future[Array[Byte]] = refused
  }

  "copyvio" should {
    "detect obama mama" in {

      val copyVio = new CopyVio(noRequests)
      val s = resourceAsString("/org/scalawiki/copyvio/barack.json")

      val seq = copyVio.parseResponse(s)

      seq.size === 5

      val suspected = seq.filter(_.isPossible)

      suspected.size === 2

      val most = suspected.head
      most.url === "http://www.whitehouse.gov/administration/president-obama/"

      val least = suspected.last
      least.url === "http://www.usconsulate.org.hk/pas/kids/pr44.htm"

    }
  }

}
