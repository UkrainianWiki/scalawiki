package org.scalawiki

import org.scalawiki.util.{HttpStub, MockBotSpec}
import org.specs2.mutable.Specification
import spray.util.pimpFuture

class EditSpec extends Specification with MockBotSpec {

  val successResponse =
    """{"edit":{"result":"Success","pageid":1776370,"title":"pageTitle","contentmodel":"wikitext"}}"""
  val errorResponse =
    """{"edit":{"result":"Error","pageid":1776370,"title":"pageTitle","contentmodel":"wikitext"}}"""

  "bot" should {
    "edit successfully" in {
      val bot: MwBot = getBot(
        HttpStub.token("cafebabe+\\"),
        HttpStub(
          Map(
            "assert" -> "bot",
            "format" -> "json",
            "text" -> "pageText",
            "token" -> "cafebabe+\\",
            "bot" -> "x",
            "title" -> "pageTitle",
            "action" -> "edit",
            "summary" -> "editsummary"
          ),
          successResponse
        )
      )

      val result =
        bot.page("pageTitle").edit("pageText", Some("editsummary")).await
      result must beEqualTo("Success")
    }

    "edit retry error once" in {
      val bot: MwBot = getBot(
        HttpStub.token("cafebabe+\\"),
        HttpStub(
          Map(
            "assert" -> "bot",
            "format" -> "json",
            "text" -> "pageText",
            "token" -> "cafebabe+\\",
            "bot" -> "x",
            "title" -> "pageTitle",
            "action" -> "edit",
            "summary" -> "editsummary"
          ),
          errorResponse
        ),
        HttpStub(
          Map(
            "assert" -> "bot",
            "format" -> "json",
            "text" -> "pageText",
            "token" -> "cafebabe+\\",
            "bot" -> "x",
            "title" -> "pageTitle",
            "action" -> "edit",
            "summary" -> "editsummary"
          ),
          successResponse
        )
      )

      val result =
        bot.page("pageTitle").edit("pageText", Some("editsummary")).await
      result must beEqualTo("Success")
    }

    "refresh an expired CSRF token and retry on badtoken" in {
      val badTokenResponse =
        """{"error":{"code":"badtoken","info":"Invalid CSRF token.","*":""}}"""
      def editStub(token: String, response: String) =
        HttpStub(
          Map(
            "assert" -> "bot",
            "format" -> "json",
            "text" -> "pageText",
            "token" -> token,
            "bot" -> "x",
            "title" -> "pageTitle",
            "action" -> "edit",
            "summary" -> "editsummary"
          ),
          response
        )

      val bot: MwBot = getBot(
        HttpStub.token("stale-token"),
        editStub("stale-token", badTokenResponse),
        // the session forgets the refused token and sends the edit again with a fresh one
        HttpStub.token("fresh-token"),
        editStub("fresh-token", successResponse)
      )

      val result =
        bot.page("pageTitle").edit("pageText", Some("editsummary")).await
      result must beEqualTo("Success")
    }
  }

}
