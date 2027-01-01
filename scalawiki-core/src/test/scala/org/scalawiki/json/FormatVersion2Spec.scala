package org.scalawiki.json

import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.query.list._
import org.scalawiki.dto.cmd.query.meta.{GlobalUserInfo, MetaParam}
import org.scalawiki.dto.cmd.query.prop._
import org.scalawiki.dto.cmd.query.{Query, TitlesParam}
import org.scalawiki.dto.{CategoryInfo => CategoryInfoDto, MwException, Page, User}
import org.scalawiki.util.TestUtils.resourceAsString
import org.specs2.mutable.Specification
import play.api.libs.json.Json

import scala.util.{Failure, Try}

/** Each example reads one answer in both formats: `formatversion=1` and `formatversion=2`. */
class FormatVersion2Spec extends Specification {

  private def fixture(name: String): String =
    resourceAsString(s"/org/scalawiki/json/v2/$name.json")

  private def pageAction(prop: PropArg): Action =
    Action(Query(TitlesParam(Seq("Example page")), Prop(prop)))

  private def listAction(list: ListArg): Action = Action(Query(ListParam(list)))

  private val users = listAction(
    Users(
      UsUsers(Seq("ExampleUser")),
      UsProp(UsEditCount, UsRegistration, UsBlockInfo, UsEmailable)
    )
  )

  private val allUsers = listAction(
    AllUsers(AuProp(Seq("editcount", "registration", "blockinfo")))
  )

  private val globalUserInfo = Action(Query(MetaParam(GlobalUserInfo())))

  /** The pages of the old answer, which the new answer must give too. */
  private def bothFormats(action: Action, name: String): Seq[Page] = {
    val oldPages = new Parser(action).parse(fixture(s"$name.v1"))
    val newPages = new Parser(action).parse(fixture(s"$name.v2"))
    oldPages must beSuccessfulTry[Seq[Page]]
    newPages === oldPages
    newPages.get
  }

  private def userOf(page: Page): User =
    page.revisions.head.user.get.asInstanceOf[User]

  "Parser" should {
    "read pages by title, one of them missing" in {
      val pages = bothFormats(pageAction(Info()), "pages")
      pages.map(p => (p.title, p.id, p.missing)) === Seq(
        ("Missing page", None, true),
        ("Example page", Some(101L), false)
      )
    }

    "read revisions with content, without slots" in {
      val revisions = bothFormats(pageAction(Revisions()), "revisions").head.revisions
      revisions.map(_.content) === Seq(Some("Second text"), None)
      revisions.map(_.revId) === Seq(Some(12L), Some(11L))
    }

    "read revisions with content in slots.main" in {
      val revisions = bothFormats(pageAction(Revisions()), "slots").head.revisions
      revisions.map(_.content) === Seq(Some("Slot text"))
    }

    "read imageinfo with metadata" in {
      val image = bothFormats(pageAction(ImageInfo()), "imageinfo").head.images.head
      image.title === "File:Example.jpg"
      val metadata = image.metadata.get.data
      metadata("Model") === "Example Camera"
      metadata("ISOSpeedRatings") === "100"
      metadata("Software") must contain("Example")
    }

    "read langlinks" in {
      val page = bothFormats(pageAction(LangLinks()), "langlinks").head
      page.langLinks === Map("de" -> "Beispiel", "uk" -> "Приклад")
    }

    "read links" in {
      val page = bothFormats(pageAction(Links()), "links").head
      page.links.map(_.title) === Seq("Linked page", "Project:Linked")
    }

    "read categories" in {
      val page = bothFormats(pageAction(Categories()), "categories").head
      page.categories === Seq("Category:First", "Category:Second")
    }

    "read categoryinfo" in {
      val page = bothFormats(pageAction(CategoryInfo), "categoryinfo").head
      page.categoryInfo === Some(CategoryInfoDto(6, 3, 2, 1))
    }

    "read users: emailable, not emailable, blocked and missing" in {
      val read = bothFormats(users, "users").map(userOf)
      read.map(_.emailable) === Seq(Some(true), Some(false), Some(false), Some(false))
      read.map(_.blocked) === Seq(Some(false), Some(false), Some(true), Some(false))
      read.map(_.missing) === Seq(false, false, false, true)
    }

    "read allusers" in {
      val read = bothFormats(allUsers, "allusers").map(userOf)
      read.map(_.blocked) === Seq(Some(false), Some(true))
      read.map(_.registration.isDefined) === Seq(false, true)
    }

    "read usercontribs" in {
      val pages = bothFormats(listAction(UserContribs()), "usercontribs")
      pages.map(_.title) === Seq("Example page")
      pages.head.revisions.map(_.revId) === Seq(Some(12L))
    }

    "read a found globaluserinfo" in {
      val page = bothFormats(globalUserInfo, "globaluserinfo").head
      page.title === "ExampleUser"
      userOf(page).sulAccounts.map(_.wiki) === Seq("ukwiki")
    }

    "read a missing globaluserinfo" in {
      val page = bothFormats(globalUserInfo, "globaluserinfo-missing").head
      page.title === "missing"
      page.revisions must beEmpty
    }

    "read a continue object" in {
      val action = pageAction(Revisions())
      def continueOf(name: String): Map[String, String] = {
        val parser = new Parser(action)
        parser.parse(fixture(name)) must beSuccessfulTry[Seq[Page]]
        parser.continue
      }
      bothFormats(action, "continue")
      val expected = Map(
        "rvcontinue" -> "20200101030405|11",
        "gcmcontinue" -> "42",
        "continue" -> "gcmcontinue||"
      )
      continueOf("continue.v1") === expected
      continueOf("continue.v2") === expected
    }

    "fail with the code and text of an errors answer" in {
      val expected: Try[Seq[Page]] = Failure(
        MwException("maxlag", "Waiting for a database server: 6 seconds lagged.")
      )
      def parse(name: String) = new Parser(pageAction(Info())).parse(fixture(name))
      parse("error.v1") === expected
      parse("error.v2") === expected
    }

    "read an answer that is already JSON" in {
      val action = pageAction(Info())
      new Parser(action).parse(Json.parse(fixture("pages.v2"))) ===
        new Parser(action).parse(fixture("pages.v1"))
    }
  }
}
