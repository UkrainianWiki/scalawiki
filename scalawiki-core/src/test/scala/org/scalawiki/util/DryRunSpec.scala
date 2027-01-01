package org.scalawiki.util

import org.scalawiki.MwBotImpl
import org.scalawiki.dto.MwException
import org.specs2.mutable.Specification
import play.api.libs.json.__

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import scala.concurrent.Await
import scala.concurrent.duration._

class DryRunSpec extends Specification with MockBotSpec {

  sequential

  "DryRun" should {

    "save an edit's text instead of sending any request" in {
      val dir = Files.createTempDirectory("dry-run-spec")
      DryRun.enable(dir.toString)
      try {
        // no HTTP stubs: any request (edit, token fetch) would throw
        val bot = getBot()
        Await.result(bot.page("Commons:Foo/Bar baz").edit("some text", Some("updating")), 5.seconds) must beEqualTo("Success")

        val file = dir.resolve(host).resolve("Commons_Foo_Bar baz.wiki")
        new String(Files.readAllBytes(file), StandardCharsets.UTF_8) === "some text"
        DryRun.skippedCount === 1L
      } finally DryRun.reset()
    }

    "skip an upload without reading the file or sending any request" in {
      val dir = Files.createTempDirectory("dry-run-spec")
      DryRun.enable(dir.toString)
      try {
        val bot = getBot()
        Await.result(bot.page("File:Chart.png").upload("no-such-file.png"), 5.seconds) === "Success"
        DryRun.skippedCount === 1L
      } finally DryRun.reset()
    }

    "send no raw write either, with or without a login" in {
      DryRun.enable(Files.createTempDirectory("dry-run-spec").toString)
      try {
        val email = Map("action" -> "emailuser", "target" -> "ExampleUser", "token" -> "cafebabe")
        val (bot, backend) = scriptedBot(testConfig(_).copy(anonymousWrites = false))()

        val lines = LogLines.of(classOf[MwBotImpl]) {
          Await.result(bot.post(email), 5.seconds) === """{"dryrun":{"action":"emailuser"}}"""
          // what a caller reads from an answer is not there: it must not pass for a success
          val reads = (__ \ "emailuser" \ "result").read[String]
          Await.result(bot.post(reads, email), 5.seconds) must throwA[MwException]("dryrun")
        }

        backend.sent must beEmpty
        DryRun.skippedCount === 2L
        lines must contain(s"Dry run: not sending action=emailuser to $host")
        lines must not(contain(contain("cafebabe")))
        lines must not(contain(contain("POST equivalent to")))
      } finally DryRun.reset()
    }

    "still read" in {
      DryRun.enable(Files.createTempDirectory("dry-run-spec").toString)
      try {
        val read = Map("action" -> "query", "titles" -> "Example")
        Await.result(getBot(HttpStub(read, "{}")).post(read), 5.seconds) === "{}"
      } finally DryRun.reset()
    }

    "turn a page title into a single safe file name" in {
      DryRun.fileName("""Commons:A/B\C*?"<>|""") === "Commons_A_B_C______"
    }
  }
}
