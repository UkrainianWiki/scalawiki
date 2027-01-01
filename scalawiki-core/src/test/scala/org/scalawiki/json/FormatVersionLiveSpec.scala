package org.scalawiki.json

import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.query.list._
import org.scalawiki.dto.cmd.query.meta.{EditCount, GlobalUserInfo, GuiProp, GuiUser}
import org.scalawiki.dto.cmd.query.meta.{Merged, MetaParam}
import org.scalawiki.dto.cmd.query.prop._
import org.scalawiki.dto.cmd.query.prop.iiprop
import org.scalawiki.dto.cmd.query.prop.rvprop._
import org.scalawiki.dto.cmd.query.{Query, TitlesParam}
import org.scalawiki.dto.Page
import org.specs2.mutable.Specification
import play.api.libs.json.{JsObject, Json}

import java.net.{URI, URLEncoder}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Try

/** Asks the live uk.wikipedia.org and Commons for one answer of each kind in both formats and
  * requires equal parses: 12 anonymous reads, one after another, only with
  * -Dscalawiki.live=true. The first refused request (429, maxlag) stops the rest.
  */
class FormatVersionLiveSpec extends Specification {

  sequential

  skipAllUnless(sys.props.get("scalawiki.live").contains("true"))

  private val ukWiki = "uk.wikipedia.org"
  private val commons = "commons.wikimedia.org"
  private val userAgent = "ScalaWiki/0.8 (https://github.com/UkrainianWiki/scalawiki)"

  private lazy val client = HttpClient.newHttpClient()

  /** The first refused request, after which nothing more is sent. */
  private var refused: Option[String] = None

  private def refuse(reason: String): Nothing = {
    refused = Some(reason)
    sys.error(reason)
  }

  private def get(host: String, params: Seq[(String, String)]): JsObject = {
    refused.foreach(reason => sys.error(s"not sent after: $reason"))
    val query = params
      .map { case (k, v) => s"$k=${URLEncoder.encode(v, UTF_8)}" }
      .mkString("&")
    val request = HttpRequest
      .newBuilder(URI.create(s"https://$host/w/api.php?$query"))
      .header("User-Agent", userAgent)
      .build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofString(UTF_8))
    if (response.statusCode != 200) refuse(s"$host answered ${response.statusCode}")
    val json = Json.parse(response.body).as[JsObject]
    if (json.keys.exists(k => k == "error" || k == "errors")) refuse(s"$host: $json")
    json
  }

  /** The parse of the new answer, which must equal the parse of the old one.
    *
    * The pages of `query.pages` are compared by title: the old format lists them in the order the
    * server found them, the new one by page id. Lists are compared in their order.
    */
  private def bothFormats(
      host: String,
      action: Action,
      extra: (String, String)*
  ): Seq[Page] = {
    val params = action.pairs ++ extra :+ ("format" -> "json")
    val old = get(host, params)
    val fresh = get(host, params ++ Seq("formatversion" -> "2", "errorformat" -> "plaintext"))
    // the two answers really are of different formats
    fresh !== old
    val oldParser = new Parser(action)
    val newParser = new Parser(action)
    val oldPages = oldParser.parse(old)
    val newPages = newParser.parse(fresh)
    oldPages must beSuccessfulTry[Seq[Page]]
    val lists = newParser.lists.nonEmpty || newParser.meta.nonEmpty
    def comparable(pages: Try[Seq[Page]]) = if (lists) pages else pages.map(_.sortBy(_.title))
    comparable(newPages) === comparable(oldPages)
    newParser.continue === oldParser.continue
    newPages.get
  }

  /** Bots of uk.wikipedia, asked for once: the later examples ask about the first of them. */
  private lazy val bots: Seq[String] = bothFormats(
    ukWiki,
    Action(
      Query(
        ListParam(
          AllUsers(
            AuGroup(Seq("bot")),
            AuWithEditsOnly(true),
            AuProp(Seq("editcount", "registration", "blockinfo")),
            AuLimit("3")
          )
        )
      )
    )
  ).map(_.title)

  "formatversion=1 and formatversion=2" should {

    "give equal pages, with revisions, langlinks, links and categories" in {
      val action = Action(
        Query(
          TitlesParam(Seq("Шаблон:!", "ScalawikiNoSuchPage")),
          Prop(
            Info(),
            Revisions(RvProp(Ids, Content, Timestamp, User, UserId, Comment, Size)),
            LangLinks(LlLimit("5")),
            Links(PlLimit("5")),
            Categories(ClLimit("5"))
          )
        )
      )
      val pages = bothFormats(ukWiki, action, "rvslots" -> "main")
      pages.map(_.missing).sorted === Seq(false, true)
      val found = pages.filterNot(_.missing).head
      found.text must beSome
      found.langLinks must not(beEmpty)
    }

    "give equal imageinfo and categoryinfo on Commons" in {
      val action = Action(
        Query(
          TitlesParam(Seq("File:Example.jpg", "Category:Test images")),
          Prop(
            ImageInfo(
              iiprop.IiProp(
                iiprop.Timestamp,
                iiprop.User,
                iiprop.Size,
                iiprop.Url,
                iiprop.Mime,
                iiprop.MediaType,
                iiprop.Metadata
              )
            ),
            CategoryInfo
          )
        )
      )
      val pages = bothFormats(commons, action)
      pages.flatMap(_.images) must not(beEmpty)
      pages.flatMap(_.categoryInfo) must not(beEmpty)
    }

    "give equal allusers" in {
      bots must haveSize(3)
    }

    "give equal users, one of them missing" in {
      val action = Action(
        Query(
          ListParam(
            Users(
              UsUsers(bots :+ "ScalawikiNoSuchUser"),
              UsProp(UsEditCount, UsRegistration, UsBlockInfo, UsEmailable)
            )
          )
        )
      )
      bothFormats(ukWiki, action) must haveSize(4)
    }

    "give equal usercontribs" in {
      val action = Action(
        Query(
          ListParam(
            UserContribs(UcUser(Seq(bots.head)), UcDir("newer"), UcLimit("3"))
          )
        )
      )
      bothFormats(ukWiki, action) must not(beEmpty)
    }

    "give equal globaluserinfo" in {
      val action = Action(
        Query(
          MetaParam(
            GlobalUserInfo(GuiUser(bots.head), GuiProp(Merged, EditCount))
          )
        )
      )
      bothFormats(ukWiki, action).flatMap(_.revisions) must not(beEmpty)
    }
  }
}
