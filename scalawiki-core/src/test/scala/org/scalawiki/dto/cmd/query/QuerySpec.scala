package org.scalawiki.dto.cmd.query

import org.scalawiki.dto.cmd.query.list.EmbeddedIn
import org.scalawiki.dto.cmd.query.prop.rvprop.{Content, Ids, RvProp}
import org.scalawiki.dto.cmd.query.prop._
import org.specs2.mutable.Specification

class QuerySpec extends Specification {

  "revision" should {
    "handle Content" in {
      val revisions = Revisions(RvProp(Ids, Content))
      revisions.hasContent === true

      val withoutContent = revisions.withoutContent
      withoutContent === Revisions(RvProp(Ids))
      withoutContent.hasContent === false
    }

    "ask for the main slot with the content" in {
      Revisions(RvProp(Ids, Content), RvLimit("max")).pairs === Seq(
        "rvprop" -> "ids|content",
        "rvlimit" -> "max",
        "rvslots" -> "main"
      )
    }

    "ask for no slot without the content" in {
      Revisions().pairs must beEmpty
      Revisions(RvProp(Ids)).pairs === Seq("rvprop" -> "ids")
      Revisions(RvProp(Ids, Content)).withoutContent.pairs === Seq("rvprop" -> "ids")
    }

    "keep the slots that the caller names" in {
      Revisions(RvProp(Content), RvSlots("*")).pairs === Seq(
        "rvprop" -> "content",
        "rvslots" -> "*"
      )
    }

    "ask for no slot with a parameter that the wiki refuses beside it" in {
      val refused = Seq[RvParam](
        RvExpandTemplates(),
        RvGenerateXml(),
        RvParse(),
        RvDiffTo(Prev),
        RvDiffToText("text"),
        RvContentFormat(TextXWiki)
      )
      refused.flatMap { param =>
        Revisions(RvProp(Content), param).pairs.filter(_._1 == "rvslots")
      } must beEmpty
    }

    "ask for the main slot beside a generator" in {
      val query = Query(
        Prop(Revisions(RvProp(Content))),
        Generator(new EmbeddedIn(Some("Template:WLM-row"), None, Set(0), Some("max")))
      )
      query.pairs.filter(_._1.endsWith("slots")) === Seq("rvslots" -> "main")
    }
  }

  "Query" should {
    "return props and revisions" in {

      val query = Query(
        Prop(
          Info(),
          Revisions(RvProp(Ids, Content))
        )
      )

      query.props === Seq(Info(), Revisions(RvProp(Ids, Content)))
      val revisions = query.revisions.get
      revisions === Revisions(RvProp(Ids, Content))
    }

    "return remove revision content parameter" in {

      val namespaces = Set(0)
      val limit = Some("max")
      val title = Some("Template:WLM-row")

      val query = Query(
        Prop(
          Info(),
          Revisions(RvProp(Ids, Content))
        ),
        Generator(
          new EmbeddedIn(title, None, namespaces, limit)
        )
      )

      val withoutContent = query.revisionsWithoutContent

      withoutContent !== query

      // TODO ignore order when comparing
      withoutContent === Query(
        Generator(
          new EmbeddedIn(title, None, namespaces, limit)
        ),
        Prop(
          Info(),
          Revisions(RvProp(Ids))
        )
      )
    }
  }
}
