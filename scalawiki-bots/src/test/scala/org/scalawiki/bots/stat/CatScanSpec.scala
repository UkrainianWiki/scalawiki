package org.scalawiki.bots.stat

import org.scalawiki.MwBotImpl
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.{Namespace, Page, Site}
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import sttp.client4.testing.BackendStub

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

class CatScanSpec extends Specification {

  // CatScan keeps the categories it has seen for the whole process: no other spec has these
  private val parent = "Category:CatScanSpec parent"
  private val leaf = "Category:CatScanSpec leaf"

  private val members = Map(
    (parent, Namespace.CATEGORY) -> Seq(leaf),
    (parent, Namespace.MAIN) -> Seq("Article of the parent"),
    (leaf, Namespace.MAIN) -> Seq("Article of the leaf")
  )

  private val bot = new MwBotImpl(Site.ukWiki, BackendStub.asynchronousFuture) {
    override def run(
        action: Action,
        context: Map[String, String],
        limit: Option[Long]
    ): Future[Iterable[Page]] = {
      val params = action.pairs.toMap
      val category = (params("gcmtitle"), params("gcmnamespace").toInt)
      Future.successful(members.getOrElse(category, Nil).map(Page(_)))
    }
  }

  "getCount" should {
    "give the articles of a category and of its subcategory without subcategories" in {
      CatScan.getCount(bot, parent).await === Set("Article of the parent", "Article of the leaf")
    }
  }
}
