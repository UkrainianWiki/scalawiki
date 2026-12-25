package org.scalawiki.wlx

import org.scalawiki.dto.Image
import org.scalawiki.wlx.dto.{Contest, ContestType, Country, Monument}
import org.scalawiki.wlx.stat.ContestStat
import org.scalawiki.wlx.stat.rating._
import org.scalawiki.wlx.stat.reports.{AuthorsStat, MostPopularMonuments, Output}
import org.specs2.mutable.Specification

/** A photo may show several monuments: it counts for each of its ids that is in the lists. */
class SeveralMonumentsPerPhotoSpec extends Specification {

  private val contest = Contest(ContestType.WLM, Country.Ukraine, 2026)

  private val house = "05-101-0001"
  private val church = "05-101-0002"
  private val bridge = "07-101-0001"
  private val unlisted = "05-101-9999"

  private val monumentDb =
    new MonumentDB(contest, Seq(house, church, bridge).map(id => Monument(id = id, name = id)))

  private def photo(pageId: Long, author: String, ids: String*): Image =
    Image(s"File:$pageId.jpg", pageId = Some(pageId), monumentIds = ids).withAuthor(author)

  private def imageDb(images: Image*): ImageDB = new ImageDB(contest, images, monumentDb)

  private def stat(current: Seq[Image], old: Seq[Image] = Nil): ContestStat =
    ContestStat(
      contest = contest,
      startYear = 2025,
      monumentDb = Some(monumentDb),
      currentYearImageDb = imageDb(current*),
      totalImageDb = imageDb((current ++ old)*)
    )

  "image db" should {

    "count a photo for each of its monuments" in {
      val both = photo(1, "A", house, church)
      val db = imageDb(both)

      db.ids === Set(house, church)
      db.byId(house) === Seq(both)
      db.byId(church) === Seq(both)
      db.idByAuthor("A") === Set(house, church)
      db.imageCountById === Map(house -> 1, church -> 1)
    }

    "count a photo whose first id is not in the lists for the others" in {
      val image = photo(1, "A", unlisted, church)
      val db = imageDb(image)

      db.sansIneligible === Seq(image)
      db.ids === Set(church)
      db.idByAuthor("A") === Set(church)
    }

    "leave out a photo with no id in the lists" in {
      val db = imageDb(photo(1, "A", unlisted), photo(2, "A"))

      db.sansIneligible must beEmpty
      db.ids must beEmpty
    }

    "count a photo that repeats an id once" in {
      val image = photo(1, "A", house, house)

      imageDb(image).byId(house) === Seq(image)
    }

    "count a photo of two regions in each, only for the monuments there" in {
      val image = photo(1, "A", house, bridge)
      val db = imageDb(image)

      db.imagesByRegion("05") === Seq(image)
      db.imagesByRegion("07") === Seq(image)
      db.idsByRegion("05") === Set(house)
      db.idsByRegion("07") === Set(bridge)
      db.authorsByRegion("07") === Set("A")
      db._byAuthorAndRegion.by("A").keys === Set("05", "07")
    }

    "count a photo of two monuments of one region once in the region" in {
      val image = photo(1, "A", house, church)

      imageDb(image).imagesByRegion("05") === Seq(image)
    }

    "count every id without a monument list" in {
      new ImageDB(contest, Seq(photo(1, "A", house, unlisted))).ids === Set(house, unlisted)
    }

    "keep a photo in the subset of any of its monuments" in {
      val image = photo(1, "A", house, bridge)
      val subSet = imageDb(image).subSet(Seq(Monument(id = bridge, name = bridge)))

      subSet.images.toSeq === Seq(image)
      subSet.ids === Set(bridge)
    }
  }

  "rating" should {

    "give an author the points of every monument of a photo" in {
      val contestStat = stat(Seq(photo(1, "A", house, church)))
      val rater = NumberOfMonuments(contestStat, 1)

      rater.rateMonumentIds(contestStat.currentYearImageDb.idByAuthor("A"), "A") === 2.0
    }

    "rate in a region only the listed monuments there" in {
      val rater = NumberOfMonuments(stat(Seq(photo(1, "A", house, bridge, unlisted))), 1)

      rater.rateRegion("05", "A") === 1.0
      rater.rateRegion("07", "A") === 1.0
    }

    "see every monument of an earlier photo as pictured" in {
      val old = photo(2, "B", house, church)
      val contestStat = stat(Seq(photo(1, "A", church)), Seq(old))

      val newlyPictured = NewlyPicturedBonus(contestStat, 10)
      newlyPictured.oldMonumentIds === Set(house, church)
      newlyPictured.oldImagesByMonumentId === Map(house -> Seq(old), church -> Seq(old))
      newlyPictured.rate(church, "A") === 0.0

      val perAuthor = NewlyPicturedPerAuthorBonus(contestStat, 10, 5)
      perAuthor.rate(church, "A") === 4.0
      perAuthor.rate(church, "B") === 0.0
    }
  }

  "photos of a settlement" should {
    "count a photo of two monuments there once" in {
      // both monuments are in Усатове (PerPlaceStat.fallbackMap)
      val ids = Seq("51-210-0074", "51-210-0075")
      val db = new ImageDB(
        contest,
        Seq(photo(1, "A", ids*), photo(2, "B", ids*), photo(3, "B", ids.head)),
        new MonumentDB(contest, ids.map(id => Monument(id = id, name = id)))
      )

      PerPlaceStat(db).imagesPerPlace.values.toSeq === Seq(3)
    }
  }

  "gallery of newly pictured monuments" should {
    "show only the monuments asked for" in {
      val gallery =
        Output.galleryByMonumentId(imageDb(photo(1, "A", house, bridge)), monumentDb, Set(house))

      gallery must contain(s"== $house ==")
      gallery must not(contain(s"== $bridge =="))
    }
  }

  "gallery of authors" should {
    "show a photo whose first id is not in the lists" in {
      val images = Map("A" -> Seq(photo(1, "A", unlisted, church)))

      new AuthorsStat().authorsImages(images, Some(monumentDb)) must contain("File:1.jpg")
    }
  }

  "most photographed monuments of a region" should {
    "leave out the monuments of other regions on the same photo" in {
      val db = imageDb(photo(1, "A", house, bridge))
      val byRegion = new MostPopularMonuments(Nil, db, monumentDb)
        .mostPopularMonumentsInRegions(db, monumentDb)

      byRegion.values.map(_.data.map(row => row.toSeq(1)).toSeq).toSet ===
        Set(Seq(s"{{nobr|$house}}"), Seq(s"{{nobr|$bridge}}"))
    }
  }
}
