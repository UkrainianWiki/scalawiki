package org.scalawiki.wlx

import org.scalawiki.MwBotImpl
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.{Page, Site}
import org.scalawiki.query.{PageQueryImplDsl, SinglePageQuery}
import org.scalawiki.util.SharedBots
import org.scalawiki.wlx.dto.{Contest, Monument}
import org.scalawiki.wlx.stat.ContestStat
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import sttp.client4.testing.BackendStub

import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.jdk.CollectionConverters._

class ListUpdaterSpec extends Specification {

  // the examples share the bot of the Ukrainian Wikipedia
  sequential

  private val contest = Contest.WLMUkraine(2026)
  private val listConfig = contest.uploadConfigs.head.listConfig

  private val id = "01-101-0001"

  private val greek = "Вікіпедія:Вікі любить пам'ятки/Грецькі пам'ятки в Україні"
  private val armenian = "Вікіпедія:Вікі любить пам'ятки/Вірменські пам'ятки в Україні"

  private def row(template: String) = s"{{$template\n| ID = $id\n| назва = Будинок\n}}"

  /** A wiki that has `texts` by title, and refuses the edits of `closed`. */
  private class Lists(texts: Map[String, String], closed: Set[String] = Set.empty)
      extends MwBotImpl(Site.ukWiki, BackendStub.asynchronousFuture) {

    private val edits = new ConcurrentLinkedQueue[String]

    /** The pages that were saved, in this order. */
    def saved: Seq[String] = edits.asScala.toSeq

    // no page has a list as its template
    override def run(
        action: Action,
        context: Map[String, String],
        limit: Option[Long]
    ): Future[Iterable[Page]] = Future.successful(Nil)

    override def page(title: String): SinglePageQuery =
      new PageQueryImplDsl(Right(Set(title)), this) {
        override def revisions(
            namespaces: Set[Int],
            props: Set[String],
            continueParam: Option[(String, String)],
            limit: Option[String]
        ): Future[Iterable[Page]] =
          Future.successful(texts.get(title).map(Page(title).withText(_)))

        override def edit(
            text: String,
            summary: Option[String],
            section: Option[String],
            token: Option[String],
            multi: Boolean,
            basetimestamp: Option[ZonedDateTime],
            baseRevId: Option[Long],
            startTimestamp: Option[ZonedDateTime]
        ): Future[String] =
          if (closed(title)) Future.failed(new RuntimeException("closed"))
          else {
            edits.add(title)
            Future.successful("Success")
          }
      }
  }

  private def monumentDb(pages: String*) = {
    val monuments = pages.map { page =>
      Monument(id = id, name = "Будинок", page = page, listConfig = Some(listConfig))
    }
    new MonumentDB(contest, monuments)
  }

  private def stat(db: MonumentDB) = {
    val images = new ImageDB(contest, Nil, Some(db))
    ContestStat(contest, 2013, Some(db), images, images)
  }

  private object EveryMonument extends MonumentUpdater {
    def needsUpdate(m: Monument): Boolean = true
    def updatedParams(m: Monument): Map[String, String] = Map("бали" -> "1")
  }

  /** The message of the failure that `fill` ends with. */
  private def failure(lists: Lists)(fill: => Future[Unit]): String =
    SharedBots.using(Site.ukWiki, lists)(fill.failed.await).getMessage

  "filling the lists" should {
    "fail with the pages that were not filled, when the others are" in {
      val text = row("ВЛП-рядок")
      val texts = Map("List 1" -> text, "List 3" -> text, "List 4" -> text)
      val lists = new Lists(texts, Set("List 3"))
      val db = monumentDb("List 1", "List 2", "List 3", "List 4")

      val message = failure(lists)(ListUpdater.updateLists(db, EveryMonument))

      message must contain("2 of 4")
      message must contain("List 2")
      message must contain("List 3: java.lang.RuntimeException: closed")
      lists.saved.toSet === Set("List 1", "List 4")
    }

    "fill the lists of the other nominations after one that fails" in {
      val lists = new Lists(
        Map(greek -> row("WLM-рядок"), armenian -> row("WLM-рядок")),
        closed = Set(greek)
      )
      val message = failure(lists) {
        ListUpdater.updateSpecialNominationLists(stat(monumentDb()), EveryMonument)
      }
      message must contain(greek)
      message must not(contain(armenian))
      lists.saved === Seq(armenian)
    }

    "go on to the nominations when a list of the contest fails, and name the pages of both" in {
      val lists = new Lists(
        Map(greek -> row("WLM-рядок"), armenian -> row("WLM-рядок")),
        closed = Set(greek)
      )
      val message = failure(lists)(RatingListFiller.fillLists(stat(monumentDb("List 1"))))

      message must contain("List 1")
      message must contain(greek)
      lists.saved === Seq(armenian)
    }

    "complete when every page is filled" in {
      val lists = new Lists(Map("List 1" -> row("ВЛП-рядок")))
      SharedBots.using(Site.ukWiki, lists) {
        ListUpdater.updateLists(monumentDb("List 1"), EveryMonument).await
      } === (())
    }
  }
}
