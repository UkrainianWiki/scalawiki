package org.scalawiki.wlx.stat.reports
import org.scalawiki.dto.markup.Table
import org.scalawiki.wlx.stat.ContestStat

import java.nio.file.{Files, Paths}
import java.time.ZonedDateTime
import scala.io.Codec

class RecentlyTaken(val stat: ContestStat) extends Reporter {

  // photos created after this instant count as "recently taken" — see
  // `dates.<year>.latest-allowed-pictured-date` in the campaign .conf; falls back
  // to 30 June of the contest year when no date is configured
  private val latestAllowedPictured: ZonedDateTime =
    contest
      .dates()
      .flatMap(_.latestAllowedPicturedInstant)
      .getOrElse(ZonedDateTime.parse(s"${contest.year}-06-30T23:59:59Z"))

  override def name: String = "RecentlyTaken"

  override def table: Table = {

    val filesList = stat.config
      .flatMap(_.recentlyTakenFiles)
      .toList
      .flatMap(file => scala.io.Source.fromFile(file).getLines().toList)

    val images = stat.currentYearImageDb.images.filter { i =>
      i.metadata.exists(_.date.exists(_.isAfter(latestAllowedPictured))) &&
      !i.specialNominations.contains(s"WLM${contest.year}-UA-interior") &&
      (filesList.isEmpty || filesList.contains(i.title))
    }

    val sql = "INSERT INTO selection (round_id, page_id, jury_id, rate) \n" +
      images
        .map { i =>
          s"(1347, ${i.pageId.get}, 2036, 0)"
        }
        .mkString("VALUES ", ",\n", ";")
    Files.write(Paths.get("RecentlyTaken.sql"), sql.getBytes(Codec.UTF8.charSet))

    val data = images.map { i =>
      List(
        s"[[:${i.title}]]",
        s"[[User:${i.author.getOrElse("")}|${i.author.getOrElse("")}]]",
        i.metadata.flatMap(_.date.map(_.toString)).getOrElse("")
      )
    }

    Table(Seq("photo", "author", "date"), data)
  }
}
