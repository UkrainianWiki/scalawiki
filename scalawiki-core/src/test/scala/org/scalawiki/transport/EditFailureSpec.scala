package org.scalawiki.transport

import org.specs2.mutable.Specification
import play.api.libs.json.Json

class EditFailureSpec extends Specification {

  private val start = "action=edit answered result=Failure: "

  private def info(reason: String): String =
    EditFailure.info(Json.obj("result" -> "Failure", "reason" -> reason))

  "EditFailure" should {
    "show at most 500 characters of what the wiki said" in {
      val around = """{"reason":""}""".length

      val whole = "x" * (500 - around)
      info(whole) === s"""$start{"reason":"$whole"}"""

      info("x" * 1000) === start + """{"reason":"""" + "x" * (500 - around + 2) + "…"
    }
  }
}
