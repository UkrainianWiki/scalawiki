package org.scalawiki.wlx.stat

import com.github.tototoshi.csv.{CSVReader, CSVWriter}
import org.scalawiki.MwBot
import org.scalawiki.dto.Image
import org.scalawiki.wlx.dto.{Contest, Monument}
import org.scalawiki.wlx.query.ImageQuery.PageRevInfo
import org.scalawiki.wlx.query.{ImageQuery, MonumentQuery}
import org.scalawiki.wlx.DeletedImagesCsv.DeletedImage
import org.scalawiki.wlx.{DeletedImagesCsv, ImageCsvExporter, ImageCsvImporter, ImageDB}
import org.specs2.concurrent.ExecutionEnv
import org.specs2.matcher.FutureMatchers
import org.specs2.mock.Mockito
import org.specs2.mutable.Specification
import spray.util.pimpFuture

import java.nio.file.{Files, Path, Paths}
import java.time.{LocalDate, ZonedDateTime}
import scala.concurrent.{Future, Promise}
import scala.util.Try

class StatisticsCsvCacheSpec(implicit ee: ExecutionEnv)
    extends Specification
    with Mockito
    with FutureMatchers {

  private val contest = Contest.WLEUkraine(2016)
  private val prevContest = contest.copy(year = 2015)
  private val campaign = contest.campaign

  private val monuments = Seq(new Monument(id = "123", name = "m"))

  private val duringContest = ZonedDateTime.parse("2016-05-01T00:00:00Z")
  private val afterContest = ZonedDateTime.parse("2017-03-01T00:00:00Z")

  private def img(title: String, id: Long, revId: Option[Long] = None): Image =
    Image(
      title,
      pageId = Some(id),
      monumentIds = Seq("123"),
      revId = revId,
      revTs = revId.map(_ => duringContest)
    )

  /** A live-sweep entry; timestamp defaults to inside the contest window. */
  private def rev(id: Long, revId: Long, ts: ZonedDateTime = duringContest): PageRevInfo =
    PageRevInfo(id, Some(revId), Some(ts))

  private def cacheDir(): Path = Files.createTempDirectory("stats-csv-cache")

  private def yearCsv(dir: Path, year: Int) =
    Paths.get(ImageCsvExporter.filename(campaign, year, isCurrent = false, dir.toString))

  private def rowCount(p: Path): Int =
    ImageCsvImporter.imagesFromCsv(p.toString).size

  /** Rewrite the CSV at `p` as an older version wrote it: without `column`. */
  private def dropColumn(p: Path, column: String): Unit = {
    val reader = CSVReader.open(p.toFile, "UTF-8")
    val rows =
      try reader.all()
      finally reader.close()
    val index = rows.head.indexOf(column)
    val writer = CSVWriter.open(p.toFile, "UTF-8")
    try writer.writeAll(rows.map(_.patch(index, Nil, 1)))
    finally writer.close()
  }

  private def newImageQuery(): ImageQuery = {
    val q = mock[ImageQuery]
    // safe defaults so an unexpected sync path doesn't NPE
    q.imageIdsFromCategory(any[Contest]) returns Future.successful(Seq.empty[PageRevInfo])
    q.imageIdsWithTemplate(any[Contest]) returns Future.successful(Seq.empty[PageRevInfo])
    q.categoryFileCount(any[Contest]) returns Future.successful(None)
    q.imagesFromCategory(any[Contest]) returns Future.successful(Nil)
    q.imagesWithTemplate(any[Contest]) returns Future.successful(Nil)
    q.imagesWithTemplateByIds(any[Contest], any[Set[Long]]) returns Future.successful(Nil)
    q.missingPageIds(any[Set[Long]]) returns Future.successful(Set.empty[Long])
    q
  }

  private def deletedCsv(dir: Path, year: Int): String =
    DeletedImagesCsv.filename(campaign, year, dir.toString)

  private def stats(
      dir: Path,
      imageQuery: ImageQuery,
      startYear: Option[Int] = None,
      csvCache: Boolean = true,
      csvCacheRefresh: Boolean = false,
      csvCacheResync: Boolean = false,
      csvCacheResyncIntervalDays: Option[Int] = None,
      imagesFromCsv: Option[String] = None,
      exportImagesCsv: Option[String] = None,
      resyncOnly: Boolean = false
  ): Statistics = {
    val monumentQuery = mock[MonumentQuery]
    monumentQuery.byMonumentTemplate(date = None) returns Future.successful(monuments)
    monumentQuery.listPageRevs(any[String]) returns Future.successful(Nil)

    val cfg = StatConfig(
      campaign = campaign,
      csvCacheDir = dir.toString,
      csvCache = csvCache,
      csvCacheRefresh = csvCacheRefresh,
      csvCacheResync = csvCacheResync || resyncOnly,
      csvCacheResyncIntervalDays = csvCacheResyncIntervalDays,
      imagesFromCsv = imagesFromCsv,
      exportImagesCsv = exportImagesCsv,
      resyncOnly = resyncOnly,
      regionalStat = resyncOnly,
      progress = false
    )
    new Statistics(contest, startYear, monumentQuery, Some(imageQuery), None, mock[MwBot], cfg)
  }

  "cache maintenance" should {
    "serialize cached year resyncs, not just cold fetches" in {
      val dir = cacheDir()
      val firstYear = contest.copy(year = 2014)
      Seq(firstYear, prevContest).foreach { c =>
        ImageCsvExporter.export(
          new ImageDB(c, Seq(img("File:A.jpg", c.year.toLong, Some(1L))), None),
          campaign,
          isCurrent = false,
          dir.toString
        )
      }
      val first = Promise[Seq[PageRevInfo]]()
      val started = Promise[Unit]()
      val q = newImageQuery()
      q.imageIdsFromCategory(firstYear) answers { (_: Any) => started.trySuccess(()); first.future }
      q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(2015L, 1L)))
      val gathered =
        stats(dir, q, startYear = Some(2014), csvCacheResync = true).gatherData(total = false)
      scala.concurrent.Await.result(started.future, scala.concurrent.duration.Duration("5s"))
      there was no(q).imageIdsFromCategory(prevContest)
      first.success(Seq(rev(2014L, 1L)))
      gathered.await.imageDbByYear(2015) must beSome
    }

    "leave the completion date unchanged and return failure after a partial refetch" in {
      val dir = cacheDir()
      val marker = dir.resolve(s"$campaign-resync.date")
      Files.write(marker, "2000-01-01".getBytes("UTF-8"))
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:Old.jpg", 1L, Some(10L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      val q = newImageQuery()
      q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(1L, 20L), rev(2L, 30L)))
      q.imagesWithTemplateByIds(prevContest, Set(1L, 2L)) returns Future.successful(Nil)
      stats(dir, q, startYear = Some(2015), resyncOnly = true).run(total = false) must_== 1
      new String(Files.readAllBytes(marker), "UTF-8") must_== "2000-01-01"
      val row = ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2015).toString).head
      row.title must_== "File:Old.jpg"
      row.revId must beSome(10L) // keep the old revision so the next run retries it
    }

    "skip reports even when report flags are supplied to a successful cache-only run" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:A.jpg", 1L, Some(10L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      val q = newImageQuery()
      q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(1L, 10L)))
      stats(dir, q, startYear = Some(2015), resyncOnly = true).run(total = false) must_== 0
      Files.exists(dir.resolve(s"$campaign-resync.date")) must beTrue
    }

    "keep the old cache and completion date when fetching a changed row fails" in {
      val dir = cacheDir()
      val path = yearCsv(dir, 2015)
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:A.jpg", 1L, Some(10L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      val before = Files.readAllBytes(path).toSeq
      val q = newImageQuery()
      q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(1L, 20L)))
      q.imagesWithTemplateByIds(prevContest, Set(1L)) returns Future.failed(
        new RuntimeException("timeout")
      )
      stats(dir, q, startYear = Some(2015), csvCacheResync = true).gatherData(total = false) must
        throwA[RuntimeException]("timeout").await
      Files.readAllBytes(path).toSeq must_== before
      Files.exists(dir.resolve(s"$campaign-resync.date")) must beFalse
    }
  }

  "past contest year" should {

    "be fetched then written to the CSV cache on the first run, read on the next" in {
      val dir = cacheDir()
      val pastImages = Seq(img("File:A.jpg", 1L))

      val q1 = newImageQuery()
      q1.imagesFromCategory(prevContest) returns Future.successful(pastImages)
      q1.imagesFromCategory(contest) returns Future.successful(Nil)

      stats(dir, q1, startYear = Some(2015)).gatherData(total = false).await

      Files.exists(yearCsv(dir, 2015)) must beTrue

      // second run: a fresh query mock that fails if asked for 2015
      val q2 = newImageQuery()
      q2.imagesFromCategory(prevContest) returns Future.failed(
        new RuntimeException("should not fetch")
      )
      q2.imagesFromCategory(contest) returns Future.successful(Nil)

      val data = stats(dir, q2, startYear = Some(2015)).gatherData(total = false).await

      data.imageDbByYear(2015).map(_.images.map(_.title).toSeq) must beSome(Seq("File:A.jpg"))
      there was no(q2).imagesFromCategory(prevContest)
    }

    "be fetched one year at a time when several years have no CSV" in {
      val dir = cacheDir()
      val contest2014 = contest.copy(year = 2014)
      val first = Promise[Seq[Image]]()

      val q = newImageQuery()
      q.imagesFromCategory(contest2014) returns first.future
      q.imagesFromCategory(prevContest) returns Future.successful(Seq(img("File:B.jpg", 2L)))
      q.imagesFromCategory(contest) returns Future.successful(Nil)

      def fetched(c: Contest): Boolean =
        Try(org.mockito.Mockito.verify(q).imagesFromCategory(c)).isSuccess
      def waitFor(condition: => Boolean): Boolean =
        (1 to 100).exists { _ => condition || { Thread.sleep(50); false } }

      val gathered = stats(dir, q, startYear = Some(2014)).gatherData(total = false)

      waitFor(fetched(contest2014)) must beTrue
      Thread.sleep(300)
      fetched(prevContest) must beFalse // queued behind 2014's fetch

      first.success(Seq(img("File:A.jpg", 1L)))
      val data = gathered.await
      data.imageDbByYear(2015).map(_.images.map(_.title).toSeq) must beSome(Seq("File:B.jpg"))
      data.imageDbByYear(2014).map(_.images.map(_.title).toSeq) must beSome(Seq("File:A.jpg"))
    }

    "be refetched and overwritten when csvCacheRefresh is set" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:Stale.jpg", 9L)), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imagesFromCategory(prevContest) returns Future.successful(Seq(img("File:Fresh.jpg", 1L)))
      q.imagesFromCategory(contest) returns Future.successful(Nil)

      val data = stats(dir, q, startYear = Some(2015), csvCacheRefresh = true)
        .gatherData(total = false)
        .await

      data.imageDbByYear(2015).map(_.images.map(_.title).toSeq) must beSome(Seq("File:Fresh.jpg"))
      ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2015).toString).map(_.title) must_== Seq(
        "File:Fresh.jpg"
      )
    }

    "be refetched and rewritten when its CSV predates a column (media_type)" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:Old.webm", 1L)), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      dropColumn(yearCsv(dir, 2015), "media_type")

      val q = newImageQuery()
      q.imagesFromCategory(prevContest) returns
        Future.successful(Seq(img("File:Old.webm", 1L).copy(mediaType = Some("VIDEO"))))
      q.imagesFromCategory(contest) returns Future.successful(Nil)

      val data = stats(dir, q, startYear = Some(2015)).gatherData(total = false).await

      data.imageDbByYear(2015).map(_.images.flatMap(_.mediaType).toSeq) must beSome(Seq("VIDEO"))
      ImageCsvImporter.hasCurrentColumns(yearCsv(dir, 2015).toString) must beTrue
      ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2015).toString).flatMap(_.mediaType) must_== Seq(
        "VIDEO"
      )
    }

    "be read verbatim (no wiki sweep) without --csv-cache-resync" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:P.jpg", 1L)), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imagesFromCategory(contest) returns Future.successful(Nil)

      val data = stats(dir, q, startYear = Some(2015)).gatherData(total = false).await

      data.imageDbByYear(2015).map(_.images.map(_.title).toSeq) must beSome(Seq("File:P.jpg"))
      there was no(q).imageIdsFromCategory(prevContest)
    }

    "be loaded slim when read verbatim or resynced, but full with --export-images-csv" in {
      val dir = cacheDir()
      val full = img("File:P.jpg", 1L, revId = Some(100L)).copy(
        url = Some("https://upload.wikimedia.org/p.jpg"),
        categories = Set("Some category", "Ineligible submissions for WLM 2015 in Ukraine")
      )
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(full), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      def pastImage(resync: Boolean = false, export: Option[String] = None): Image = {
        val q = newImageQuery()
        q.imagesFromCategory(contest) returns Future.successful(Nil)
        q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(1L, 100L)))
        stats(dir, q, startYear = Some(2015), csvCacheResync = resync, exportImagesCsv = export)
          .gatherData(total = false)
          .await
          .imageDbByYear(2015)
          .get
          .images
          .head
      }

      val slim = pastImage()
      slim.title must_== "File:P.jpg"
      slim.monumentIds must_== Seq("123")
      slim.url must beNone
      slim.revId must beNone
      slim.categories must_== Set("Ineligible submissions for WLM 2015 in Ukraine")

      pastImage(resync = true) must_== slim
      pastImage(export = Some(cacheDir().toString)) must_== full
      // the cached CSV still has everything
      ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2015).toString) must_== Seq(full)
    }

    "with --csv-cache-resync: keep unchanged, refetch changed, drop deleted" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(
          prevContest,
          Seq(
            img("File:Keep.jpg", 1L, revId = Some(100L)),
            img("File:Edited.jpg", 2L, revId = Some(200L)),
            img("File:Deleted.jpg", 3L, revId = Some(300L))
          ),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(prevContest) returns Future.successful(
        Seq(
          rev(1L, 100L), // unchanged
          rev(2L, 222L) // revid bumped -> changed
          // id 3 absent -> deleted
        )
      )
      q.imagesWithTemplateByIds(prevContest, Set(2L)) returns
        Future.successful(Seq(img("File:Edited-v2.jpg", 2L, revId = Some(222L))))

      val data = stats(dir, q, startYear = Some(2015), csvCacheResync = true)
        .gatherData(total = false)
        .await

      data.imageDbByYear(2015).get.images.map(_.title).toSet must_==
        Set("File:Keep.jpg", "File:Edited-v2.jpg")
      there was one(q).imagesWithTemplateByIds(prevContest, Set(2L))
    }

    "with --csv-cache-resync: leave the CSV of an unchanged year as it is" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:P.jpg", 1L, revId = Some(100L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      val csv = yearCsv(dir, 2015)
      val writtenAt = java.nio.file.attribute.FileTime.fromMillis(0)
      Files.setLastModifiedTime(csv, writtenAt)

      val q = newImageQuery()
      q.imagesFromCategory(contest) returns Future.successful(Nil)
      q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(1L, 100L)))

      val data = stats(dir, q, startYear = Some(2015), csvCacheResync = true)
        .gatherData(total = false)
        .await

      data.imageDbByYear(2015).get.images.map(_.title) must_== Seq("File:P.jpg")
      Files.getLastModifiedTime(csv) must_== writtenAt
      there was no(q).imagesWithTemplateByIds(any[Contest], any[Set[Long]])
    }

    "with --csv-cache-resync: rewrite a changed year's CSV in full, but keep it slim in memory" in {
      val dir = cacheDir()
      val kept = img("File:Keep.jpg", 1L, revId = Some(100L)).copy(
        url = Some("https://upload.wikimedia.org/keep.jpg"),
        categories = Set("Some category")
      )
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(kept, img("File:Edited.jpg", 2L, revId = Some(200L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val edited = img("File:Edited-v2.jpg", 2L, revId = Some(222L))
        .copy(url = Some("https://upload.wikimedia.org/e.jpg"))
      val q = newImageQuery()
      q.imagesFromCategory(contest) returns Future.successful(Nil)
      q.imageIdsFromCategory(prevContest) returns Future.successful(
        Seq(rev(1L, 100L), rev(2L, 222L))
      )
      q.imagesWithTemplateByIds(prevContest, Set(2L)) returns Future.successful(Seq(edited))

      val data = stats(dir, q, startYear = Some(2015), csvCacheResync = true)
        .gatherData(total = false)
        .await

      val images = data.imageDbByYear(2015).get.images
      images.map(_.title).toSet must_== Set("File:Keep.jpg", "File:Edited-v2.jpg")
      images.flatMap(_.url) must beEmpty
      images.flatMap(_.revId) must beEmpty

      val rewritten = ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2015).toString)
      rewritten.find(_.title == "File:Keep.jpg") must beSome(kept)
      rewritten.find(_.title == "File:Edited-v2.jpg").flatMap(_.url) must_== edited.url
    }

    "with --csv-cache-resync-interval: resync only when the last resync is that many days old" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:P.jpg", 1L, revId = Some(100L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      val dateFile = dir.resolve(s"$campaign-resync.date")
      val today = java.time.LocalDate.now

      def run(): ImageQuery = {
        val q = newImageQuery()
        q.imagesFromCategory(contest) returns Future.successful(Nil)
        q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(1L, 100L)))
        stats(
          dir,
          q,
          startYear = Some(2015),
          csvCacheResync = true,
          csvCacheResyncIntervalDays = Some(7)
        )
          .gatherData(total = false)
          .await
        q
      }

      // never resynced: due, and the date is recorded
      there was one(run()).imageIdsFromCategory(prevContest)
      new String(Files.readAllBytes(dateFile)).trim must_== today.toString

      // resynced 6 days ago: not due
      Files.write(dateFile, today.minusDays(6).toString.getBytes)
      there was no(run()).imageIdsFromCategory(prevContest)
      new String(Files.readAllBytes(dateFile)).trim must_== today.minusDays(6).toString

      // 7 days ago: due again
      Files.write(dateFile, today.minusDays(7).toString.getBytes)
      there was one(run()).imageIdsFromCategory(prevContest)
      new String(Files.readAllBytes(dateFile)).trim must_== today.toString
    }

    "with --csv-cache-resync: migrate a row with no revid using the upload-window end" in {
      // WLE UA 2015 upload window closed 2015-05-31 (dates.2015 in wle_ua.conf),
      // so that instant is the "changed since" cut-off for the no-revid rows.
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(
          prevContest,
          Seq(
            img("File:Untouched.jpg", 1L), // no revid, no revTs
            img("File:LaterEdit.jpg", 2L)
          ),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(prevContest) returns Future.successful(
        Seq(
          rev(1L, 10L, ts = ZonedDateTime.parse("2015-05-15T00:00:00Z")), // during contest -> keep
          rev(
            2L,
            20L,
            ts = ZonedDateTime.parse("2015-07-01T00:00:00Z")
          ) // after window closed -> refetch
        )
      )
      q.imagesWithTemplateByIds(prevContest, Set(2L)) returns
        Future.successful(Seq(img("File:LaterEdit-v2.jpg", 2L, revId = Some(20L))))

      val data = stats(dir, q, startYear = Some(2015), csvCacheResync = true)
        .gatherData(total = false)
        .await

      data.imageDbByYear(2015).get.images.map(_.title).toSet must_==
        Set("File:Untouched.jpg", "File:LaterEdit-v2.jpg")
      there was one(q).imagesWithTemplateByIds(prevContest, Set(2L))
      // kept row got its revid backfilled from the sweep
      ImageCsvImporter
        .imagesFromCsv(yearCsv(dir, 2015).toString)
        .find(_.title == "File:Untouched.jpg")
        .flatMap(_.revId) must beSome(10L)
    }

    "with --csv-cache-resync: keep cached rows when the category sweep looks truncated" in {
      val dir = cacheDir()
      val marker = dir.resolve(s"$campaign-resync.date")
      Files.write(marker, "2000-01-01".getBytes("UTF-8"))
      ImageCsvExporter.export(
        new ImageDB(
          prevContest,
          (1 to 10).map(i => img(s"File:P$i.jpg", i.toLong, revId = Some(i.toLong))),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      // only 2 of 10 ids came back, and categoryinfo says there should be 10
      q.imageIdsFromCategory(prevContest) returns Future.successful(Seq(rev(1L, 1L), rev(2L, 2L)))
      q.categoryFileCount(prevContest) returns Future.successful(Some(10L))

      val data = stats(dir, q, startYear = Some(2015), csvCacheResync = true)
        .gatherData(total = false)
        .await

      // nothing dropped, nothing refetched
      data.imageDbByYear(2015).get.images.map(_.title).toSet must_== (1 to 10)
        .map(i => s"File:P$i.jpg")
        .toSet
      there was no(q).imagesWithTemplateByIds(any[Contest], any[Set[Long]])
      new String(Files.readAllBytes(marker), "UTF-8") must_== "2000-01-01"
    }
  }

  "current contest year" should {

    "incrementally sync: keep cached images, pull only newly added ids" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(img("File:Old.jpg", 1L, revId = Some(1L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 1L), rev(2L, 2L)))
      q.imagesWithTemplateByIds(contest, Set(2L)) returns Future.successful(
        Seq(img("File:New.jpg", 2L))
      )

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSet must_== Set("File:Old.jpg", "File:New.jpg")
      rowCount(yearCsv(dir, 2016)) must_== 2
      there was no(q).imagesFromCategory(contest)
    }

    "refetch a cached image whose revision changed" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(img("File:Stale.jpg", 1L, revId = Some(1L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 99L)))
      q.imagesWithTemplateByIds(contest, Set(1L)) returns
        Future.successful(Seq(img("File:Fixed.jpg", 1L, revId = Some(99L))))

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSeq must_== Seq("File:Fixed.jpg")
      there was one(q).imagesWithTemplateByIds(contest, Set(1L))
    }

    "keep a refetched image in its cached position, appending only new ones" in {
      // reports list images in DB order: moving a changed file to the end would
      // reshuffle the published galleries although nothing in them changed
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(
          contest,
          Seq(
            img("File:A.jpg", 1L, revId = Some(1L)),
            img("File:B.jpg", 2L, revId = Some(2L)),
            img("File:C.jpg", 3L, revId = Some(3L))
          ),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns
        Future.successful(Seq(rev(4L, 4L), rev(3L, 3L), rev(2L, 22L), rev(1L, 1L)))
      q.imagesWithTemplateByIds(contest, Set(2L, 4L)) returns
        Future.successful(
          Seq(img("File:D.jpg", 4L, revId = Some(4L)), img("File:B.jpg", 2L, revId = Some(22L)))
        )

      val data = stats(dir, q).gatherData(total = false).await

      val expected = Seq("File:A.jpg", "File:B.jpg", "File:C.jpg", "File:D.jpg")
      data.currentYearImageDb.images.map(_.title).toSeq must_== expected
      ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2016).toString).map(_.title) must_== expected
    }

    "keep a cached image whose current revision is revision-deleted (no revid in the sweep)" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(img("File:RevDel.jpg", 1L, revId = Some(5L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(PageRevInfo(1L, None, None)))

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSeq must_== Seq("File:RevDel.jpg")
      there was no(q).imagesWithTemplateByIds(any[Contest], any[Set[Long]])
    }

    "keep cached rows when the sweep is empty but the category is not" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(
          contest,
          Seq(
            img("File:A.jpg", 1L, revId = Some(1L)),
            img("File:B.jpg", 2L, revId = Some(2L))
          ),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq.empty[PageRevInfo])

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSet must_== Set("File:A.jpg", "File:B.jpg")
    }

    "drop cached images no longer in the category" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(
          contest,
          Seq(
            img("File:Keep.jpg", 1L, revId = Some(1L)),
            img("File:Gone.jpg", 2L, revId = Some(2L))
          ),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 1L)))

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSeq must_== Seq("File:Keep.jpg")
      there was no(q).imagesWithTemplateByIds(any[Contest], any[Set[Long]])
    }

    "keep the files Commons deleted in the deleted-files CSV, and drop those that only left the category" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(
          contest,
          Seq(
            img("File:Keep.jpg", 1L, revId = Some(1L)),
            img("File:Deleted.jpg", 2L, revId = Some(2L)),
            img("File:Moved.jpg", 3L, revId = Some(3L))
          ),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 1L)))
      q.categoryFileCount(contest) returns Future.successful(Some(1L)) // the sweep is complete
      q.missingPageIds(Set(2L, 3L)) returns Future.successful(Set(2L))

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSeq must_== Seq("File:Keep.jpg")
      ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2016).toString).map(_.title) must_== Seq(
        "File:Keep.jpg"
      )
      val deleted = DeletedImagesCsv.read(deletedCsv(dir, 2016))
      deleted.map(d => (d.image.title, d.detected)) must_== Seq("File:Deleted.jpg" -> LocalDate.now)
      deleted.head.image.monumentIds must_== Seq("123")
    }

    "keep every gone file for the next run when Commons can't say which were deleted" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(
          contest,
          Seq(
            img("File:Keep.jpg", 1L, revId = Some(1L)),
            img("File:Gone.jpg", 2L, revId = Some(2L))
          ),
          None
        ),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 1L)))
      q.missingPageIds(Set(2L)) returns Future.failed(new RuntimeException("Commons is down"))

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSet must_== Set(
        "File:Keep.jpg",
        "File:Gone.jpg"
      )
      rowCount(yearCsv(dir, 2016)) must_== 2
      new java.io.File(deletedCsv(dir, 2016)).exists must beFalse
    }

    "take a deleted file listed again out of the deleted-files CSV, keeping the others" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(img("File:Keep.jpg", 1L, revId = Some(1L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      DeletedImagesCsv.write(
        deletedCsv(dir, 2016),
        Seq(
          DeletedImage(img("File:Back.jpg", 2L, revId = Some(2L)), LocalDate.parse("2026-01-01")),
          DeletedImage(img("File:Gone.jpg", 3L, revId = Some(3L)), LocalDate.parse("2026-01-02"))
        )
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 1L), rev(2L, 2L)))
      q.imagesWithTemplateByIds(contest, Set(2L)) returns
        Future.successful(Seq(img("File:Back.jpg", 2L, revId = Some(2L))))

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSet must_== Set(
        "File:Keep.jpg",
        "File:Back.jpg"
      )
      DeletedImagesCsv.read(deletedCsv(dir, 2016)).map(d => (d.image.title, d.detected)) must_==
        Seq("File:Gone.jpg" -> LocalDate.parse("2026-01-02"))
    }

    "be fully fetched and cached when no CSV exists yet" in {
      val dir = cacheDir()
      val q = newImageQuery()
      q.imagesFromCategory(contest) returns Future.successful(Seq(img("File:A.jpg", 1L)))

      val data = stats(dir, q).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSeq must_== Seq("File:A.jpg")
      rowCount(yearCsv(dir, 2016)) must_== 1
    }
  }

  "all-images CSV" should {

    def totalCsv(dir: Path): String = ImageCsvExporter.totalFilename(campaign, dir.toString)

    "be read as the per-year images plus its other rows; an old CSV repeating per-year rows is rewritten without them" in {
      val dir = cacheDir()
      val perYear = img("File:A.jpg", 1L, revId = Some(10L))
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(perYear), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      // old format: the all-images CSV also holds a (staler) copy of the per-year image
      val staleCopy = perYear.copy(monumentIds = Seq("999"), revId = Some(9L))
      ImageCsvExporter.exportTotal(
        new ImageDB(contest, Seq(staleCopy, img("File:X.jpg", 5L, revId = Some(50L))), None),
        campaign,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 10L)))

      val data = stats(dir, q).gatherData(total = true).await

      data.totalImageDb.images.map(_.title).toSeq must_== Seq("File:A.jpg", "File:X.jpg")
      // the per-year copy wins, and it is the same object, not a second copy
      data.totalImageDb.images.head.monumentIds must_== Seq("123")
      data.totalImageDb.images.head must beTheSameAs(data.currentYearImageDb.images.head)
      ImageCsvImporter.imagesFromCsv(totalCsv(dir)).map(_.title) must_== Seq("File:X.jpg")
      there was no(q).imagesWithTemplateByIds(any[Contest], any[Set[Long]])
    }

    "on a full fetch, cache only the images not in the per-year CSVs" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(img("File:A.jpg", 1L, revId = Some(10L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 10L)))
      q.imageIdsWithTemplate(contest) returns Future.successful(Seq(rev(1L, 10L), rev(5L, 50L)))
      q.imagesWithTemplateByIds(contest, Set(5L)) returns
        Future.successful(Seq(img("File:X.jpg", 5L, revId = Some(50L))))

      val data = stats(dir, q).gatherData(total = true).await

      data.totalImageDb.images.map(_.title).toSeq must_== Seq("File:A.jpg", "File:X.jpg")
      ImageCsvImporter.imagesFromCsv(totalCsv(dir)).map(_.title) must_== Seq("File:X.jpg")
    }

    "with --csv-cache-resync: diff only the rows not in the per-year CSVs" in {
      val dir = cacheDir()
      val perYear = img("File:A.jpg", 1L, revId = Some(10L))
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(perYear), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      // old format, with a copy of file 1 at an older revision than the live one
      ImageCsvExporter.exportTotal(
        new ImageDB(
          contest,
          Seq(perYear.copy(revId = Some(9L)), img("File:X.jpg", 5L, revId = Some(50L))),
          None
        ),
        campaign,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 10L)))
      q.imageIdsWithTemplate(contest) returns Future.successful(Seq(rev(1L, 10L), rev(5L, 50L)))

      val data = stats(dir, q, csvCacheResync = true).gatherData(total = true).await

      data.totalImageDb.images.map(_.title).toSeq must_== Seq("File:A.jpg", "File:X.jpg")
      // file 1 is synced by the per-year CSV, not refetched for the all-images one
      there was no(q).imagesWithTemplateByIds(any[Contest], any[Set[Long]])
      ImageCsvImporter.imagesFromCsv(totalCsv(dir)).map(_.title) must_== Seq("File:X.jpg")
    }

    "with --csv-cache-resync: keep its files Commons deleted in the all-time deleted-files CSV" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(img("File:A.jpg", 1L, revId = Some(10L))), None),
        campaign,
        isCurrent = false,
        dir.toString
      )
      ImageCsvExporter.exportTotal(
        new ImageDB(
          contest,
          Seq(img("File:X.jpg", 5L, revId = Some(50L)), img("File:Y.jpg", 6L, revId = Some(60L))),
          None
        ),
        campaign,
        dir.toString
      )

      val q = newImageQuery()
      q.imageIdsFromCategory(contest) returns Future.successful(Seq(rev(1L, 10L)))
      q.imageIdsWithTemplate(contest) returns Future.successful(Seq(rev(1L, 10L), rev(5L, 50L)))
      q.missingPageIds(Set(6L)) returns Future.successful(Set(6L))

      val data = stats(dir, q, csvCacheResync = true).gatherData(total = true).await

      data.totalImageDb.images.map(_.title).toSeq must_== Seq("File:A.jpg", "File:X.jpg")
      DeletedImagesCsv
        .read(DeletedImagesCsv.totalFilename(campaign, dir.toString))
        .map(_.image.title) must_==
        Seq("File:Y.jpg")
    }

    "with --csv-cache-resync: refetch changed rows and keep uk.wiki images" in {
      val dir = cacheDir()
      val total = Seq(
        img("File:C-keep.jpg", 1L, revId = Some(11L)),
        img("File:C-edit.jpg", 2L, revId = Some(22L)),
        img("File:Wiki.jpg", 900L, revId = Some(90L))
      )
      ImageCsvExporter.exportTotal(new ImageDB(contest, total, None), campaign, dir.toString)
      // also a current-year CSV so the per-year sync doesn't fetch
      ImageCsvExporter.export(
        new ImageDB(contest, Nil, None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val commons = newImageQuery()
      commons.imageIdsFromCategory(contest) returns Future.successful(Seq.empty[PageRevInfo])
      commons.imageIdsWithTemplate(contest) returns Future.successful(
        Seq(rev(1L, 11L), rev(2L, 999L))
      )
      commons.imagesWithTemplateByIds(contest, Set(2L)) returns
        Future.successful(Seq(img("File:C-edit-v2.jpg", 2L, revId = Some(999L))))

      val wiki = mock[ImageQuery]
      wiki.imagesWithTemplate(contest) returns Future.successful(Seq(img("File:Wiki.jpg", 900L)))

      val monumentQuery = mock[MonumentQuery]
      monumentQuery.byMonumentTemplate(date = None) returns Future.successful(monuments)
      val cfg = StatConfig(campaign = campaign, csvCacheDir = dir.toString, csvCacheResync = true)
      val st =
        new Statistics(contest, None, monumentQuery, Some(commons), Some(wiki), mock[MwBot], cfg)

      val data = st.gatherData(total = true).await

      data.totalImageDb.images.map(_.title).toSet must_==
        Set("File:C-keep.jpg", "File:C-edit-v2.jpg", "File:Wiki.jpg")
    }

    "with --csv-cache-resync: keep cached uk.wiki rows when the uk.wiki refetch comes back empty" in {
      val dir = cacheDir()
      val total = Seq(
        img("File:C-keep.jpg", 1L, revId = Some(11L)),
        img("File:Wiki1.jpg", 900L, revId = Some(90L)),
        img("File:Wiki2.jpg", 901L, revId = Some(91L))
      )
      ImageCsvExporter.exportTotal(new ImageDB(contest, total, None), campaign, dir.toString)

      val commons = newImageQuery()
      commons.imageIdsFromCategory(contest) returns Future.successful(Seq.empty[PageRevInfo])
      commons.imageIdsWithTemplate(contest) returns Future.successful(Seq(rev(1L, 11L)))

      val wiki = mock[ImageQuery]
      // transient failure: the fetch resolves but returns nothing
      wiki.imagesWithTemplate(contest) returns Future.successful(Nil)

      val monumentQuery = mock[MonumentQuery]
      monumentQuery.byMonumentTemplate(date = None) returns Future.successful(monuments)
      val cfg = StatConfig(campaign = campaign, csvCacheDir = dir.toString, csvCacheResync = true)
      val st =
        new Statistics(contest, None, monumentQuery, Some(commons), Some(wiki), mock[MwBot], cfg)

      val data = st.gatherData(total = true).await

      data.totalImageDb.images.map(_.title).toSet must_==
        Set("File:C-keep.jpg", "File:Wiki1.jpg", "File:Wiki2.jpg")
    }
  }

  "csvCache = false" should {
    "always fetch and never touch the CSV cache" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(contest, Seq(img("File:Cached.jpg", 1L)), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imagesFromCategory(contest) returns Future.successful(Seq(img("File:Fetched.jpg", 7L)))

      val data = stats(dir, q, csvCache = false).gatherData(total = false).await

      data.currentYearImageDb.images.map(_.title).toSeq must_== Seq("File:Fetched.jpg")
      there was no(q).imageIdsFromCategory(contest)
      // cache file left untouched
      ImageCsvImporter.imagesFromCsv(yearCsv(dir, 2016).toString).map(_.title) must_== Seq(
        "File:Cached.jpg"
      )
    }
  }

  "--images-from-csv with --csv-cache-refresh" should {
    "still read the strict CSVs (refresh applies only to the automatic cache)" in {
      val dir = cacheDir()
      ImageCsvExporter.export(
        new ImageDB(prevContest, Seq(img("File:Strict.jpg", 1L)), None),
        campaign,
        isCurrent = false,
        dir.toString
      )

      val q = newImageQuery()
      q.imagesFromCategory(prevContest) returns Future.failed(
        new RuntimeException("should not fetch")
      )
      q.imagesFromCategory(contest) returns Future.successful(Nil)

      val data = stats(
        dir,
        q,
        startYear = Some(2015),
        csvCacheRefresh = true,
        imagesFromCsv = Some(dir.toString)
      ).gatherData(total = false).await

      data.imageDbByYear(2015).map(_.images.map(_.title).toSeq) must beSome(Seq("File:Strict.jpg"))
      there was no(q).imagesFromCategory(prevContest)
    }
  }
}
