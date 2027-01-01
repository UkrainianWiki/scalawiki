package org.scalawiki.wlx.stat.reports

import org.scalawiki.util.{LogLines, WriteWatcher}
import org.scalawiki.wlx.ImageDB
import org.scalawiki.wlx.dto.Contest
import org.scalawiki.wlx.stat.progress.{Progress, ProgressTask}
import org.scalawiki.wlx.stat.{ContestStat, StatConfig, Statistics}
import org.specs2.mutable.Specification

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration.Duration

class ReportRunnerSpec extends Specification {

  // the examples share the WriteWatcher
  sequential

  private val contest = Contest.WLMUkraine(2015)
  private val images = new ImageDB(contest, Nil, None)
  private val stat = ContestStat(contest, contest.year, None, images, images)

  "a run whose writes do not end in time" should {
    "be incomplete, and count and name them" in {
      val runner = new ReportRunner(stat, StatConfig(contest.campaign), Duration.Zero) {
        override protected def output(task: ProgressTask): Seq[(String, Throwable)] = {
          Seq("one", "two").foreach(WriteWatcher.submit(_)(() => Future.never))
          Nil
        }
      }
      WriteWatcher.reset()
      WriteWatcher.enable()
      Progress.configure(false)
      var failures = 0
      val summary =
        try LogLines.events("org.scalawiki.wlx.progress") { failures = runner.run() }
        finally WriteWatcher.reset()
      val printed = summary.map(_.getFormattedMessage).mkString("\n")

      failures === 2
      printed must contain("Publish summary: INCOMPLETE")
      printed must contain("- one: ")
      printed must contain("- two: ")
    }
  }

  "the exit status" should {
    "be 0 only for a run without failures" in {
      // a system keeps the lowest eight bits of it
      Seq(0, 1, 255, 256, 512).map(Statistics.exitStatus) === Seq(0, 1, 255, 255, 255)
    }
  }
}
