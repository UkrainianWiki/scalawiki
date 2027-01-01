package org.scalawiki.util

import org.specs2.mutable.Specification

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{ConcurrentLinkedQueue, CyclicBarrier}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._
import scala.concurrent.{Await, Future, Promise}
import scala.jdk.CollectionConverters._
import scala.util.{Failure, Try}

class FutureCacheSpec extends Specification {

  private def result[T](future: Future[T]): T = Await.result(future, 10.seconds)

  private val boom = new RuntimeException("boom")

  "FutureCache" should {

    "run genValue once while the first value is still pending" in {
      val cache = new FutureCache[String, Int]
      val calls = new AtomicInteger()
      val gate = Promise[Int]()
      def gen(): Future[Int] = { calls.incrementAndGet(); gate.future }

      val first = cache("k", () => gen())
      val second = cache("k", () => gen())
      gate.success(1)

      result(first) === 1
      result(second) === 1
      calls.get === 1
    }

    "give a thread asking while genValue runs the same value" in {
      val cache = new FutureCache[String, Int]
      val calls = new AtomicInteger()
      var other: Future[Int] = Future.failed(boom)

      val first = cache(
        "k",
        () => {
          calls.incrementAndGet()
          val thread = new Thread(() => {
            other = cache("k", () => Future.successful(calls.incrementAndGet()))
          })
          thread.start()
          thread.join()
          Future.successful(1)
        }
      )

      result(first) === 1
      result(other) === 1
      calls.get === 1
    }

    "run genValue once for threads released together" in {
      val cache = new FutureCache[String, Int]
      val calls = new AtomicInteger()
      val gate = Promise[Int]()
      val barrier = new CyclicBarrier(8)
      val values = new ConcurrentLinkedQueue[Future[Int]]()
      val threads = Seq.fill(8)(new Thread(() => {
        barrier.await()
        values.add(cache("k", () => { calls.incrementAndGet(); gate.future }))
        ()
      }))
      threads.foreach(_.start())
      threads.foreach(_.join())
      gate.success(1)

      values.asScala.toSeq.map(result) === Seq.fill(8)(1)
      calls.get === 1
    }

    "not keep a failed value" in {
      val cache = new FutureCache[String, Int]

      Try(result(cache("k", () => Future.failed(boom)))) === Failure(boom)
      cache.get("k") must beNone
      result(cache("k", () => Future.successful(2))) === 2
    }

    "give a failed future, and keep nothing, when genValue throws" in {
      val cache = new FutureCache[String, Int]

      val failed = cache("k", () => throw boom)

      Try(result(failed)) === Failure(boom)
      cache.get("k") must beNone
      cache.size === 0
    }

    "keep a newer value when an older pending one fails" in {
      val cache = new FutureCache[String, Int]
      val gate = Promise[Int]()
      val older = cache("k", () => gate.future)
      cache.put("k", Future.successful(2))

      gate.failure(boom)

      Try(result(older)) === Failure(boom)
      cache.get("k").map(result) === Some(2)
    }

    "keep a newer value when genValue throws" in {
      val cache = new FutureCache[String, Int]

      val failed = cache(
        "k",
        () => {
          cache.put("k", Future.successful(2))
          throw boom
        }
      )

      Try(result(failed)) === Failure(boom)
      cache.get("k").map(result) === Some(2)
    }

    "return what was put, and not keep a failed put" in {
      val cache = new FutureCache[String, Int]

      result(cache.put("a", Future.successful(1))) === 1
      cache.get("a").map(result) === Some(1)
      Try(result(cache.put("b", Future.failed(boom)))) === Failure(boom)
      cache.get("b") must beNone
    }

    "have keys and size, and forget on remove and clear" in {
      val cache = new FutureCache[String, Int]
      cache.put("a", Future.successful(1))
      cache.put("b", Future.successful(2))

      cache.keys === Set("a", "b")
      cache.size === 2
      cache.remove("a")
      cache.keys === Set("b")
      cache.clear()
      cache.size === 0
    }
  }
}
