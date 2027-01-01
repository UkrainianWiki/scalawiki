package org.scalawiki.container

import org.scalawiki.dto.Page
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.query.list._
import org.scalawiki.dto.cmd.query.prop.rvprop.{Content, Ids, RvProp}
import org.scalawiki.dto.cmd.query.prop.{Info, Prop, Revisions}
import org.scalawiki.dto.cmd.query.{Generator, Query}

class ReadContainerSpec extends ContainerSpec {

  /** In the order of the category. */
  private val titles = Seq("А", "Б", "В", "Г", "Ґ").map(letter => s"Read $letter")

  private val category = "Category:Read by batches"

  private val batch = CmLimit("2")

  /** Five pages in the category: three batches of two. */
  private lazy val made: Unit = {
    // the ids must not be in the order of the category
    Seq(3, 0, 4, 1, 2).map(titles).foreach { title =>
      val key = titles.indexOf(title)
      now(wiki.exampleBot.page(title).edit(s"text of $title [[$category|$key]]")) must beSaved
    }
    def members = {
      val answer = wiki.query("list" -> "categorymembers", "cmtitle" -> category)
      (answer \\ "title").map(_.as[String]).toList
    }
    members must be_==(titles.toList).eventually
    ()
  }

  /** What the bot reads, and in how many requests. */
  private def read(action: Action): (Seq[Page], Int) = {
    val proxy = new LosingProxy(wiki.port, None)
    try {
      val pages = now(wiki.anonymous(proxy.port).run(action)).toSeq
      (pages, proxy.requests("query").size)
    } finally proxy.close()
  }

  "a read in several requests" should {
    "give every page of a category once, in its order" in {
      made
      val (pages, requests) =
        read(Action(Query(ListParam(CategoryMembers(CmTitle(category), batch)))))

      requests === 3
      pages.map(_.title) === titles
    }

    "give every page of a generator once, in its order, with its text" in {
      made
      val (pages, requests) = read(
        Action(
          Query(
            Prop(Info(), Revisions(RvProp(Ids, Content))),
            Generator(CategoryMembers(CmTitle(category), batch))
          )
        )
      )

      requests === 3
      pages.map(_.title) === titles
      pages.flatMap(_.id) !== pages.flatMap(_.id).sorted
      pages.map(_.text) === titles.map { title =>
        Some(s"text of $title [[$category|${titles.indexOf(title)}]]")
      }
    }
  }
}
