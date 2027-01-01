package org.scalawiki.bots.stat.zachte

import org.jsoup.Jsoup
import org.scalawiki.MwBot
import org.scalawiki.http.HttpClient

import scala.jdk.CollectionConverters._
import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration.Duration

object UkWikiStat {

  def main(args: Array[String]): Unit = {
    val http = HttpClient.get()
    val bot = MwBot.fromHost(MwBot.commons)
    val lang = "UK"
    val site = "Wikipedia"
    val url = s"https://stats.wikimedia.org/EN/Tables$site$lang.htm"

    val read = http.get(url).map { html =>
      val doc = Jsoup.parse(html)
      val table = doc.select("table#table1").first()
      val rows = table.select("tr").asScala
      for (row <- rows) {
        val cols = row.select("td")
      }
    }
    Await.result(read, Duration.Inf)
  }
}
