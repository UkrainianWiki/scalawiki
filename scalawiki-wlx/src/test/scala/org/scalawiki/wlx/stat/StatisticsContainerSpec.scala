package org.scalawiki.wlx.stat

import org.scalawiki.MwBot
import org.scalawiki.container.{Account, ContainerSpec}
import org.scalawiki.util.{DryRun, WriteWatcher}
import org.scalawiki.wlx.dto.Contest
import org.scalawiki.wlx.query.{ImageQuery, MonumentQuery}
import play.api.libs.json.JsObject

import java.nio.file.{Files, Paths}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

/** The whole statistics run of a contest made up of one list and three pictures. The container is
  * both Commons and the Ukrainian Wikipedia: the reports ask for the bots of these two by name, and
  * are given the container's. The JVM itself knows no such hosts (`build.sbt`).
  */
class StatisticsContainerSpec extends ContainerSpec {

  private val year = 2024
  private val contest = Contest.byCampaign("wlm-ua", year)
  private val hosts = Seq(MwBot.commons, MwBot.ukWiki)

  private val list = "Вікіпедія:Вікі любить пам'ятки/Приклад"
  private val objects = "Commons:Wiki Loves Monuments 2024 in Ukraine/" +
    "Number of objects pictured by uploader"
  private val popular = "Commons:Wiki Loves Monuments in Ukraine/Most photographed objects"
  private val recentlyTaken = "Commons:Wiki Loves Monuments 2024 in Ukraine/RecentlyTaken"
  private val regions = "Commons:Wiki Loves Monuments in Ukraine/Regional statistics"

  /** An edit in the words of [[WriteWatcher]]. */
  private def edit(page: String) = s"edit localhost / Title($page)"

  private def row(id: String, name: String, photo: String) =
    s"{{ВЛП-рядок\n| ID = $id\n| назва = $name\n| фото = $photo\n| галерея = \n}}"

  private def listText(photo: String) =
    s"Список\n${row("80-391-0001", "Будинок", photo)}\n${row("80-391-0002", "Церква", "")}\nкінець"

  private val fewReports = StatConfig(
    contest.campaign,
    years = Seq(year),
    fillLists = true,
    mostPopularMonuments = true,
    csvCache = false,
    progress = false
  )

  private val reports = fewReports.copy(regionalStat = true, authorsStat = true)

  /** The contest in the wiki: the first monument has pictures of two authors, the second none. */
  private lazy val made: Unit = {
    now(wiki.exampleBot.page(list).edit(listText(""))) must beSaved
    val pictures =
      Seq("Дім 1" -> "ExampleUser", "Дім 2" -> "ExampleUser", "Дім 3" -> "ExampleAdmin")
    for (((name, author), seed) <- pictures.zipWithIndex) {
      val text = s"{{Information|author=[[User:$author|$author]]}}\n" +
        s"{{Monument Ukraine|80-391-0001}}\n[[${contest.imagesCategory}]]"
      now(wiki.exampleBot.page(s"$name.png").upload(png(seed).toString, Some(text))) must beSaved
    }
    def listed(params: (String, String)*) =
      (wiki.query(params*) \\ "title").map(_.as[String]).toSet
    listed("list" -> "categorymembers", "cmtitle" -> contest.imagesCategory) must
      haveSize[Set[String]](3).eventually
    listed("list" -> "embeddedin", "eititle" -> "Template:ВЛП-рядок") must
      be_==(Set(list)).eventually
    ()
  }

  /** @param failures
    *   their number, which is the exit status
    * @param unsaved
    *   the writes that failed, in the words of [[WriteWatcher]], sorted
    */
  private case class Ended(failures: Int, unsaved: Seq[String])

  /** Runs the statistics as its `main` does, with the bot of `account` for every wiki. */
  private def run(account: Account, config: StatConfig): Ended = keepingRecentlyTaken {
    val bot = wiki.bot(account)
    hosts.foreach(MwBot.cache.put(_, Future.successful(bot)))
    WriteWatcher.enable()
    try {
      val failures = new Statistics(
        contest,
        startYear = Some(year),
        monumentQuery = MonumentQuery.create(contest)(using bot),
        imageQuery = Some(ImageQuery.create(using bot)),
        bot = bot,
        config = Some(config)
      ).run(total = false)
      Ended(failures, WriteWatcher.recordedFailures.map { case (write, _) => write }.sorted)
    } finally {
      WriteWatcher.reset()
      hosts.foreach(MwBot.cache.remove)
    }
  }

  /** A report writes `RecentlyTaken.sql` to the working directory. One that was there before, from
    * a real run, is set aside meanwhile.
    */
  private def keepingRecentlyTaken[T](body: => T): T = {
    val file = Paths.get("RecentlyTaken.sql")
    val aside = Paths.get("RecentlyTaken.sql.before-container-spec")
    val wasThere = Files.exists(file)
    if (wasThere) Files.move(file, aside)
    try body
    finally {
      Files.deleteIfExists(file)
      if (wasThere) Files.move(aside, file)
      ()
    }
  }

  private def changes: Seq[JsObject] =
    (wiki.query("list" -> "recentchanges", "rclimit" -> "max") \ "query" \ "recentchanges")
      .as[Seq[JsObject]]

  "the statistics of a contest" should {
    "change nothing in a dry run, and leave the pages in files" in {
      made
      val before = changes

      withTempDir("statistics-dry-run") { dir =>
        DryRun.enable(dir.toString)
        val ended =
          try run(wiki.botAccount, reports)
          finally DryRun.reset()

        ended === Ended(0, Nil)
        changes === before
        val saved = dir.resolve("localhost").resolve("Вікіпедія_Вікі любить пам'ятки_Приклад.wiki")
        Files.readString(saved) must contain("Дім")
      }
    }

    "count every report that could not be published" in {
      made
      val ended = run(wiki.userAccount, fewReports)

      // the lists are gone through twice, for the year and for all years
      ended.unsaved === Seq(recentlyTaken, popular, list, list).map(edit)
      // and each of these four writes fails its step too: the two reports and the two passes
      ended.failures === 8
      wiki.texts(list) === Seq(listText(""))
      wiki.revisions(popular) must beEmpty
    }

    "fill the list and publish the reports" in {
      made
      run(wiki.botAccount, reports) === Ended(0, Nil)

      val texts = wiki.texts(list)
      texts must haveSize(2)
      Seq("Дім 1.png", "Дім 2.png", "Дім 3.png").map(listText) must contain(texts.head)
      wiki.texts(objects).head must (contain("ExampleUser") and contain("ExampleAdmin"))
      wiki.texts(regions).head must contain("Київ")
      wiki.texts("Commons:Wiki Loves Monuments in Ukraine/Автори Київ") === Seq(
        "# {{#target:User_talk:ExampleAdmin|}}\n# {{#target:User_talk:ExampleUser|}}"
      )
      wiki.texts(popular).head must contain("80-391-0001")
    }
  }
}
