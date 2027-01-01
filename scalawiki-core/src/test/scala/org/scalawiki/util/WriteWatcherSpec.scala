package org.scalawiki.util

import org.scalawiki.dto.MwException
import org.slf4j.LoggerFactory
import org.specs2.mutable.Specification

import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext, Future, Promise, blocking}

class WriteWatcherSpec extends Specification {

  sequential

  import ExecutionContext.Implicits.global

  "disabled WriteWatcher" should {
    "run the op immediately and not track it" in {
      WriteWatcher.reset()
      val ran = new AtomicInteger(0)
      val f = WriteWatcher.submit("x")(() => Future { ran.incrementAndGet(); 1 })
      Await.result(f, 2.seconds) === 1
      WriteWatcher.completedCount === 0L
      WriteWatcher.awaitQuiescence() === Nil
    }
  }

  "enabled WriteWatcher" should {

    "throttle concurrent writes to maxConcurrent and complete them all" in {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val inFlight = new AtomicInteger(0)
        val peak = new AtomicInteger(0)
        val gates = (1 to 20).map(_ => Promise[Int]())

        val futures = gates.map { p =>
          WriteWatcher.submit("w") { () =>
            val n = inFlight.incrementAndGet()
            peak.updateAndGet(m => math.max(m, n))
            p.future.map { v => inFlight.decrementAndGet(); v }
          }
        }

        // nothing finishes until we release the gates
        Thread.sleep(200)
        gates.zipWithIndex.foreach { case (p, i) => p.success(i) }

        val failures = WriteWatcher.awaitQuiescence(settle = 500.millis)
        Await.result(Future.sequence(futures), 5.seconds).sum === (0 until 20).sum
        failures === Nil
        WriteWatcher.completedCount === 20L
        peak.get() must be_<=(4)
      } finally WriteWatcher.reset()
    }

    "record and surface a failed write" in {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val boom = new RuntimeException("boom")
        val f = WriteWatcher.submit("bad")(() => Future.failed[Int](boom))
        Await.result(f.failed, 2.seconds) === boom

        val failures = WriteWatcher.awaitQuiescence(settle = 300.millis)
        failures.map(_._1) === Seq("bad")
        failures.map(_._2) === Seq(boom)
      } finally WriteWatcher.reset()
    }

    "log an expected refusal of the wiki in one line, and count it as dropped" in {
      val name = "WriteWatcherSpec.expected"
      WriteWatcher.reset()
      WriteWatcher.enable(LoggerFactory.getLogger(name))
      try {
        val refused = MwException("429", "<html>\n  Too many requests\n</html>")
        val boom = new RuntimeException("boom")
        val events = LogLines.events(name) {
          Seq("limited" -> refused, "bad" -> boom).foreach { case (desc, e) =>
            Await.result(
              WriteWatcher.submit(desc)(() => Future.failed[Int](e)).failed,
              2.seconds
            )
          }
        }
        events.map(_.getFormattedMessage) === Seq(
          "wiki write failed: limited: 429: <html> Too many requests </html>",
          "wiki write failed: bad"
        )
        events.map(_.getLevel.toString) === Seq("ERROR", "ERROR")
        events.map(e => Option(e.getThrowableProxy).map(_.getMessage)) === Seq(None, Some("boom"))

        WriteWatcher.recordedFailures.map(_._2).toSet === Set(refused, boom)
        WriteWatcher.completedCount === 2L
      } finally WriteWatcher.reset()
    }

    "drain writes submitted from an earlier write's completion callback" in {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val count = new AtomicInteger(0)
        def chain(n: Int): Future[Int] =
          WriteWatcher.submit(s"w$n") { () =>
            Future {
              count.incrementAndGet()
              if (n > 0) { chain(n - 1); () }
              n
            }
          }
        Await.result(chain(30), 5.seconds) === 30
        WriteWatcher.awaitQuiescence(settle = 500.millis) === Nil
        count.get() === 31
        WriteWatcher.completedCount === 31L
        WriteWatcher.inFlightCount === 0
      } finally WriteWatcher.reset()
    }

    "report (completed, submitted) progress while draining" in {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val gates = (1 to 8).map(_ => Promise[Int]())
        val futures = gates.map(p => WriteWatcher.submit("w")(() => p.future))

        WriteWatcher.submittedCount === 8L

        @volatile var lastDone = -1L
        @volatile var lastSubmitted = -1L
        // the wait holds its thread, and the writes need one too
        val progress = Future {
          blocking {
            WriteWatcher.awaitQuiescence(
              settle = 300.millis,
              onProgress = (done, submitted) => { lastDone = done; lastSubmitted = submitted }
            )
          }
        }

        Thread.sleep(150)
        lastDone === 0L
        gates.take(5).zipWithIndex.foreach { case (p, i) => p.success(i) }
        Thread.sleep(300)
        lastDone must be_>=(5L)
        gates.drop(5).zipWithIndex.foreach { case (p, i) => p.success(i) }

        Await.result(progress, 5.seconds) === Nil
        Await.result(Future.sequence(futures), 5.seconds)
        lastDone === 8L
        lastSubmitted === 8L
      } finally WriteWatcher.reset()
    }

    "give the writes that did not end in time as failures, in their order" in {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val boom = new RuntimeException("boom")
        val failed = WriteWatcher.submit("failed")(() => Future.failed[Int](boom))
        Await.result(failed.failed, 2.seconds)
        // more than the watcher starts at once, so that some are still in its queue
        val unfinished = (1 to 10).map(n => s"write $n")
        unfinished.foreach(WriteWatcher.submit(_)(() => Future.never))

        val failures = WriteWatcher.awaitQuiescence(hardLimit = Duration.Zero)

        failures.map { case (write, _) => write } === "failed" +: unfinished
        failures.tail.map { case (_, error) => error } must
          contain(beAnInstanceOf[TimeoutException]).forall
      } finally WriteWatcher.reset()
    }

    "give nothing when the time is over and every write has ended" in {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        Await.result(WriteWatcher.submit("saved")(() => Future.successful(1)), 2.seconds)
        WriteWatcher.awaitQuiescence(hardLimit = Duration.Zero) === Nil
      } finally WriteWatcher.reset()
    }

    "propagate a benign failure to the caller but not record it" in {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val conflict = new RuntimeException("editconflict")
        val f = WriteWatcher.submit("conflicted", benign = _ => true)(() =>
          Future.failed[Int](conflict)
        )
        Await.result(f.failed, 2.seconds) === conflict

        val failures = WriteWatcher.awaitQuiescence(settle = 300.millis)
        failures === Nil
        WriteWatcher.completedCount === 1L
      } finally WriteWatcher.reset()
    }
  }
}
