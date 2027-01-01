package org.scalawiki.wlx.query

import org.scalawiki.MwBotImpl
import org.scalawiki.util.{HttpStub, MockBotSpec, WriteWatcher}
import org.scalawiki.wlx.dto.Contest
import org.scalawiki.wlx.stat.{StatConfig, Statistics}
import org.specs2.mutable.Specification
import spray.util.pimpFuture

/** The page on which a full fetch of the lists names those that hold monuments of several regions.
  */
class DifferentRegionIdsSpec extends Specification with MockBotSpec {

  // the examples share the WriteWatcher
  sequential

  private val contest = Contest.WLMUkraine(2015)
  private val page = s"Вікіпедія:${contest.name}/differentRegionIds"

  private val lists = HttpStub(
    Map(
      "action" -> "query",
      "generator" -> "embeddedin",
      "geititle" -> "Template:ВЛП-рядок",
      "geinamespace" -> "4|0",
      "geilimit" -> "100",
      "prop" -> "info|revisions",
      "rvprop" -> "timestamp|userid|comment|content|ids|user",
      "continue" -> ""
    ),
    """{"query":{"pages":[{"pageid":1,"ns":4,"title":"List","revisions":[{"revid":1,
      |"content":"{{ВЛП-рядок|ID=01-101-0001}}{{ВЛП-рядок|ID=02-101-0001}}"}]}]}}""".stripMargin
      .replace("\n", "")
  )

  private val edit = HttpStub(
    Map(
      "action" -> "edit",
      "title" -> page,
      "text" -> "* [[List]]: 01-101, 02-101",
      "bot" -> "",
      "assert" -> "bot",
      "token" -> "t"
    ),
    """{"errors":[{"code":"protectedpage","text":"no"}]}"""
  )

  private val config = StatConfig(contest.campaign)

  private def ids(bot: MwBotImpl, config: StatConfig): Seq[String] =
    Statistics.monumentQuery(contest, config)(using bot).byMonumentTemplate().await.map(_.id).toSeq

  "a full fetch of the lists" should {
    "give the monuments when the page cannot be saved, which counts as a failed write" in {
      val (bot, backend) = scriptedBot()(lists.step, HttpStub.token("t").step, edit.step)
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        ids(bot, config) === Seq("01-101-0001", "02-101-0001")
        backend.sent must haveSize(3)
        WriteWatcher.recordedFailures.map { case (write, _) => write } ===
          Seq(s"edit $host / Title($page)")
      } finally WriteWatcher.reset()
    }

    "write nothing when only the caches are synced" in {
      val (bot, backend) = scriptedBot()(lists.step, HttpStub.token("t").step, edit.step)
      ids(bot, config.copy(resyncOnly = true)) === Seq("01-101-0001", "02-101-0001")
      backend.sent must haveSize(1)
    }
  }
}
