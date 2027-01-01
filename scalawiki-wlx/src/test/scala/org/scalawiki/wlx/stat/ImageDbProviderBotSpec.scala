package org.scalawiki.wlx.stat

import org.mockito.IdiomaticMockito
import org.scalawiki.{MwBot, MwBotImpl}
import org.scalawiki.dto.{Page, Site}
import org.scalawiki.dto.cmd.Action
import org.scalawiki.http.HttpClient
import org.scalawiki.wlx.MonumentDB
import org.scalawiki.wlx.dto.Contest
import org.scalawiki.wlx.stat.cache.ImageDbProvider
import org.specs2.mutable.Specification
import spray.util.pimpFuture

import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.concurrent.duration._
import scala.util.Try

class ImageDbProviderBotSpec extends Specification with IdiomaticMockito {

  // a year nothing else uses, so that no folder of an earlier run stands for it
  private val contest = Contest.WLEUkraine(1999)

  /** Runs `test` with `bot` as the shared bot of its site, and puts back what was there. */
  private def withSharedBot[T](site: Site, bot: MwBot)(test: => T): T = {
    val previous = MwBot.cache.get(site.domain)
    MwBot.cache.remove(site.domain)
    MwBot.cache.put(site.domain, Future.successful(bot))
    try test
    finally {
      MwBot.cache.remove(site.domain)
      previous.foreach(MwBot.cache.put(site.domain, _))
    }
  }

  "an ImageDbProvider without an image query" should {
    "fetch through the shared Commons bot and keep no request cache" in {
      val actions = new ConcurrentLinkedQueue[Action]()
      // the HTTP client is a mock: a bot built around it reaches no wiki either
      val bot = new MwBotImpl(Site.commons, mock[HttpClient]) {
        override def run(
            action: Action,
            context: Map[String, String],
            limit: Option[Long]
        ): Future[Iterable[Page]] = {
          actions.add(action)
          Future.successful(Nil)
        }
      }
      val provider =
        new ImageDbProvider(contest, None, None, StatConfig("wle-ua", csvCache = false))

      val fetched = withSharedBot(Site.commons, bot) {
        Try(
          provider
            .perYear(Some(new MonumentDB(contest, Nil)))(contest.copy(year = 1998))
            .await(10.seconds)
        )
      }

      new File("http-cache", "wle-UA-1998").exists() must beFalse
      actions.isEmpty must beFalse
      fetched must beSuccessfulTry
    }
  }
}
