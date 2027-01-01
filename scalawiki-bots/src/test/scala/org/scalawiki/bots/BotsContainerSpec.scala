package org.scalawiki.bots

import better.files.File
import com.typesafe.config.ConfigFactory
import org.scalawiki.bots.museum.{EntryImage, Pereiaslav}
import org.scalawiki.bots.stat.{ArticleStatBot, ArticlesEvent, CatScan}
import org.scalawiki.container.{ContainerSpec, WikiContainer}
import play.api.libs.json.JsValue

import java.time.ZonedDateTime
import scala.jdk.CollectionConverters._

/** The bots whose work takes a given [[org.scalawiki.MwBot]]. */
class BotsContainerSpec extends ContainerSpec {

  private def edit(title: String, text: String) =
    now(wiki.exampleBot.page(title).edit(text)) must beSaved

  /** The titles that a query gives, when the wiki has brought its lists up to date. */
  private def titles(answer: => JsValue): Set[String] =
    (answer \\ "title").map(_.as[String]).toSet

  "PageFromFileBot" should {
    "give pages that are saved as they are in the file, and read back to the same file" in {
      val file =
        """{{-start-}}
          |'''З файлу (один)'''
          |Перша & сторінка
          |{{-end-}}
          |{{-start-}}
          |'''З файлу: два'''
          |== Друга ==
          |* рядок
          |{{-end-}}""".stripMargin

      val pages = PageFromFileBot.pages(file).iterator.toSeq
      pages.foreach(page => edit(page.title, page.text.get))

      wiki.texts("З файлу (один)") === Seq("'''З файлу (один)'''\nПерша & сторінка")
      wiki.texts("З файлу: два") === Seq("'''З файлу: два'''\n== Друга ==\n* рядок")
      val saved = pages.map(page => page.withText(now(wiki.exampleBot.pageText(page.title))))
      PageFromFileBot.join(saved, includeTitle = false) === file
    }
  }

  "CatScan" should {
    "find the pages of a category and of those below it" in {
      edit("Scan top page", "[[Category:Scan top]]")
      edit("Category:Scan below", "[[Category:Scan top]]")
      edit("Scan below page", "[[Category:Scan below]]")
      edit("Category:Scan empty", "[[Category:Scan top]]")
      def members(category: String) =
        titles(wiki.query("list" -> "categorymembers", "cmtitle" -> category))
      members("Category:Scan top") must be_==(
        Set("Scan top page", "Category:Scan below", "Category:Scan empty")
      ).eventually
      members("Category:Scan below") must be_==(Set("Scan below page")).eventually

      now(CatScan.getCount(wiki.exampleBot, "Category:Scan top")) ===
        Set("Scan top page", "Scan below page")
    }
  }

  "ArticleStatBot" should {
    "count what was written in the articles of an event" in {
      edit("Stat new", "десять")
      edit("Talk:Stat new", "{{ExampleNew}}")
      edit("Stat improved", "one")
      now(wiki.admin.page("Stat improved").edit("one two"))
      edit("Talk:Stat improved", "{{ExampleImproved}}")
      for (kind <- Seq("New", "Improved"))
        titles(wiki.query("list" -> "embeddedin", "eititle" -> s"Template:Example$kind")) must
          be_==(Set(s"Talk:Stat ${kind.toLowerCase}")).eventually
      val today = ZonedDateTime.now
      val event = ArticlesEvent(
        "event",
        today.minusDays(1),
        today.plusDays(1),
        "ExampleNew",
        "ExampleImproved"
      )

      val stat = now(new ArticleStatBot()(using wiki.exampleBot).stat(event))

      val sizes = stat.revStats.map(page => page.page.title -> page.addedOrRewritten).toMap
      sizes.keySet === Set("Stat new", "Stat improved")
      sizes("Stat new") === 12L
      stat.revStats.find(_.page.title == "Stat improved").map(_.users) ===
        Some(Set("ExampleBot", "ExampleAdmin"))
      stat.asWiki must contain("[[Stat new]]")
    }
  }

  "Pereiaslav" should {
    "upload a picture with its description" in {
      val home = File.newTemporaryDirectory("pereiaslav")
      val settings = Map(
        "home" -> home.pathAsString,
        "lang" -> "uk",
        "host" -> WikiContainer.Host,
        "table-page" -> "Table",
        "wlm-page" -> "List"
      )
      val picture = EntryImage(
        png(7).toString,
        uploadTitle = Some("Музей, вхід"),
        wikiDescription = Some("Вхід до музею")
      )

      val bot = new Pereiaslav(ConfigFactory.parseMap(settings.asJava))
      now(bot.upload(picture, wiki.exampleBot)) must beSaved

      wiki.files("Музей, вхід.png") must haveSize(1)
      wiki.texts("File:Музей, вхід.png").head must contain("Вхід до музею")
    }
  }
}
