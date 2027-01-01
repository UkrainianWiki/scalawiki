package org.scalawiki.util

import org.specs2.mutable.Specification
import spray.util.pimpFuture

import scala.concurrent.duration._
import scala.concurrent.{Future, Promise, TimeoutException}

// outside spray.util: the forms a caller of the library writes
class PimpedFutureSpec extends Specification {

  "pimpFuture" should {

    "await with the default timeout and with a given one" in {
      Future.successful(1).await === 1
      Future.successful(2).await(using 5.minutes) === 2
    }

    "be ready with the default timeout and with a given one" in {
      val future = Future.successful(1)

      pimpFuture(future).ready.isCompleted must beTrue
      pimpFuture(future).ready(using 5.minutes).isCompleted must beTrue
    }

    "give up after the given timeout" in {
      Promise[Int]().future.await(using Duration.Zero) must throwA[TimeoutException]
    }
  }
}
