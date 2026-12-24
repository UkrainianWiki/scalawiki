package org.scalawiki.copyvio

import org.scalawiki.dto.Page
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.query.prop._
import org.scalawiki.dto.cmd.query.{PageIdsParam, Query}
import org.scalawiki.http.HttpClient
import org.scalawiki.query.QueryLibrary
import org.scalawiki.{MwBot, WithBot}
import play.api.libs.functional.syntax._
import play.api.libs.json.{Json, _}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

class CopyVio(val http: HttpClient) {

  implicit val sourceReads: Reads[CopyVioSource] =
    ((__ \ "url").read[String] ~
      (__ \ "confidence").read[Double] ~
      (__ \ "violation").read[String] ~
      (__ \ "skipped").read[Boolean])(CopyVioSource.apply)

  val sourcesReads = (__ \ "sources").read[Seq[CopyVioSource]]

  def baseUrl(project: String = "wikipedia", lang: String = "uk") =
    s"https://tools.wmflabs.org/copyvios/api.json?version=1&action=search&project=$project&lang=$lang"

  def search(
      title: String,
      lang: String = "uk",
      project: String = "wikipedia"
  ) =
    http.get(baseUrl(project, lang) + s"&title=$title") map parseResponse

  def searchByRevId(
      revId: Long,
      lang: String = "uk",
      project: String = "wikipedia"
  ) =
    http.get(baseUrl(project, lang) + s"&oldid=$revId") map parseResponse

  def searchByPage(page: Page) = {
    println(s"# [[${page.title}]]")
    searchByRevId(page.revisions.head.revId.get)
  }

  def parseResponse(body: String) = Json.parse(body).validate(using sourcesReads).get

}

object CopyVio extends WithBot with QueryLibrary {

  val host = MwBot.ukWiki

  def pagesByIds(ids: Iterable[Long]): Future[Iterable[Page]] = {
    import org.scalawiki.dto.cmd.query.prop.rvprop._

    val action = Action(
      Query(
        PageIdsParam(ids),
        Prop(Info(), Revisions(RvProp(Ids) /*,RvLimit("max")*/ ))
      )
    )

    bot.run(action)
  }

  def main(args: Array[String]): Unit = {
    val copyVio = new CopyVio(HttpClient.get())

    for (
      revIds <- articlesWithTemplate("Вікіпедія любить пам'ятки");
      pages <- pagesByIds(revIds);
      page <- pages;
      sources <- copyVio.searchByPage(page);
      suspected <- sources.filter(_.isPossible)
    ) {
      println(
        s"## url: [${suspected.url}], violation ${suspected.violation}, confidence ${suspected.confidence}"
      )
    }
  }
}
