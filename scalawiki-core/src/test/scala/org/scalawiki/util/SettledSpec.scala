package org.scalawiki.util

import org.specs2.mutable.Specification
import spray.util.pimpFuture

import java.io.ByteArrayOutputStream
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.util.{Failure, Success, Try}

class SettledSpec extends Specification {

  private val error = new IllegalStateException("protected")

  private def printed(work: => Int): (Int, String) = {
    val out = new ByteArrayOutputStream
    val status = Console.withOut(out)(work)
    (status, out.toString("UTF-8"))
  }

  "Settled" should {
    "end when all of the work has, though one of it fails" in {
      val last = Promise[String]()
      val settled = Settled.traverse(Seq("a", "b", "c")) {
        case "a" => Future.failed(error)
        case "b" => Future.successful("saved b")
        case _   => last.future
      }

      // what could end it too early has happened when this has
      Future.failed[String](error).failed.await
      settled.isCompleted must beFalse
      last.success("saved c")
      settled.await ===
        Seq("a" -> Failure(error), "b" -> Success("saved b"), "c" -> Success("saved c"))
    }

    "go on when the work of one cannot be started" in {
      val settled = Settled.traverse(Seq("a", "b")) { item =>
        if (item == "a") throw error else Future.successful(item)
      }
      settled.await === Seq("a" -> Failure(error), "b" -> Success("b"))
    }

    "report the failures and give the exit status" in {
      val results = Seq[(String, Try[Any])]("a" -> Failure(error), "b" -> Success(1))

      val (status, text) = printed(Settled.report(results))
      status === 1
      text must contain("a: java.lang.IllegalStateException: protected")
      text must not(contain("b:"))
      printed(Settled.report(results.tail)) === (0 -> "")
    }
  }
}
