package org.scalawiki.wlx

import org.scalawiki.MwBot
import org.scalawiki.dto.markup.SwTemplate
import org.scalawiki.edit.{PageUpdateTask, PageUpdater}
import org.scalawiki.wikitext.SwebleParser
import org.scalawiki.wlx.dto.{Monument, SpecialNomination}
import org.scalawiki.wlx.stat.ContestStat
import org.sweble.wikitext.engine.config.WikiConfig
import org.sweble.wikitext.engine.utils.DefaultConfigEnWp
import org.sweble.wikitext.parser.nodes.WtTemplate

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.util.{Failure, Success, Try}

object ListUpdater {

  /** Update every list page for `monumentDb`. [[org.scalawiki.edit.PageUpdater]] processes the
    * pages serially; callers chain the returned future so one list pass finishes before
    * the next starts.
    *
    * @return
    *   completes when all pages have been gone through; fails with a [[ListUpdateException]] that
    *   names the pages that were not updated, if there are any
    */
  def updateLists(
      monumentDb: MonumentDB,
      monumentUpdater: MonumentUpdater
  ): Future[Unit] = {
    val task = new ListUpdaterTask(MwBot.ukWiki, monumentDb, monumentUpdater)
    val updater = new PageUpdater(task)
    updater.update().map { outcomes =>
      val failures = outcomes.collect { case (title, Failure(error)) => title -> error }
      if (failures.nonEmpty) {
        val pages = failures.map { case (title, error) => s"$title: $error" }
        throw new ListUpdateException(
          s"${failures.size} of ${outcomes.size} list page(s) not updated: ${pages.mkString("; ")}",
          failures.map { case (_, error) => error }
        )
      }
    }
  }

  /** Runs the passes over the lists one after another, each of them also after one that failed.
    *
    * @return
    *   completes when all have ended; fails with the failures of all
    */
  def inOrder(passes: (() => Future[Unit])*): Future[Unit] = {
    val outcomes = passes.foldLeft(Future.successful(Vector.empty[Try[Unit]])) { (done, pass) =>
      for {
        before <- done
        outcome <- Future.unit.flatMap(_ => pass()).transform(Success(_))
      } yield before :+ outcome
    }
    outcomes.map(_.collect { case Failure(error) => error }).flatMap {
      case Seq()      => Future.unit
      case Seq(error) => Future.failed(error)
      case errors     =>
        Future.failed(new ListUpdateException(errors.map(_.getMessage).mkString("; "), errors))
    }
  }

  /** Run `monumentUpdater` over the separate wiki pages that hold special
    * nomination (thematic) monument lists. [[updateLists]] never visits them
    * because they are not part of the per-region `monumentDb`. Mirrors
    * `ReporterRegistry.fillSpecialNominationLists`.
    *
    * One nomination after another; each is gone through even when one before it failed, and
    * the future then fails at the end as that of [[inOrder]].
    */
  def updateSpecialNominationLists(
      stat: ContestStat,
      monumentUpdater: MonumentUpdater
  ): Future[Unit] = {
    val nominations = SpecialNomination.nominations.filter(_.listTemplate.nonEmpty)

    SpecialNomination.getMonumentsMap(nominations, stat).flatMap { monumentsMap =>
      val passes = for {
        nomination <- nominations
        listTemplate <- nomination.listTemplate
        monuments = monumentsMap.getOrElse(nomination, Nil)
        if monuments.nonEmpty
      } yield { () =>
        val nominationContest = stat.contest.copy(
          uploadConfigs = stat.contest.uploadConfigs match {
            case head +: tail => head.copy(listTemplate = listTemplate) +: tail
            case empty        => empty
          }
        )
        updateLists(
          new MonumentDB(nominationContest, monuments.toSeq),
          monumentUpdater
        )
      }

      inOrder(passes*)
    }
  }
}

/** Some of the lists were not updated.
  *
  * @param errors
  *   why, at least one
  */
class ListUpdateException(message: String, errors: Seq[Throwable])
    extends RuntimeException(message, errors.head) {
  errors.tail.foreach(addSuppressed)
}

trait MonumentUpdater {
  def needsUpdate(m: Monument): Boolean
  def updatedParams(m: Monument): Map[String, String]
}

class ListUpdaterTask(
    val host: String,
    monumentDb: MonumentDB,
    monumentUpdater: MonumentUpdater
) extends PageUpdateTask
    with SwebleParser {

  val config: WikiConfig = DefaultConfigEnWp.generate

  val titles: Set[String] = pagesToFill(monumentDb)

  val uploadConfig = monumentDb.contest.uploadConfigs.head

  override def updatePage(title: String, pageText: String): (String, String) = {
    val template = uploadConfig.listTemplate
    val wlxParser = new WlxTemplateParser(uploadConfig.listConfig, title)
    var updated: Int = 0

    def mapper(wtTemplate: WtTemplate) = {
      val swTemplate = new SwTemplate(wtTemplate)
      val monument = wlxParser.templateToMonument(swTemplate.template)

      if (needsUpdate(monument)) {
        updated += 1

        val updates = monumentUpdater.updatedParams(monument)

        updates.foreach { case (name, value) =>
          swTemplate.setTemplateParam(name, value)
        }
      }
    }

    val noComments = pageText
      .replace("<!--", "<x-comment>")
      .replace("-->", "</x-comment>")

    val newText = replace(
      noComments,
      { case t: WtTemplate if getTemplateName(t) == template => t },
      mapper
    )

    val withComments = newText
      .replace("<x-comment>", "<!--")
      .replace("</x-comment>", "-->")

    val comment = s"updated $updated monument(s)"
    (withComments, comment)
  }

  def needsUpdate(m: Monument): Boolean = monumentUpdater.needsUpdate(m)

  def pagesToFill(monumentDb: MonumentDB): Set[String] = {

    val monumentsToFill = monumentDb.monuments.filter(needsUpdate)

    println(s"NewIds: ${monumentsToFill.size}")

    val titles = monumentsToFill.map(_.page).toSet

    println(s"pages: ${titles.size}")
    titles
  }
}
