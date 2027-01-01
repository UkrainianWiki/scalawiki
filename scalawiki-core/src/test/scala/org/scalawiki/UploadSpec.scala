package org.scalawiki

import org.scalawiki.dto.MwException
import org.scalawiki.json.MwReads
import org.scalawiki.query.PageQueryImplDsl
import org.scalawiki.util._
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import ua.org.wikimedia.mediawiki4s.testkit.{Reply, Step}

import java.net.SocketException
import java.nio.file.{Files, NoSuchFileException}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Promise

class UploadSpec extends Specification with MockBotSpec {

  // some examples switch on the write watcher, which all bots share
  sequential

  private val upload = Map(
    "action" -> "upload",
    "filename" -> "File:Chart.png",
    "comment" -> "update",
    "assert" -> "bot",
    "token" -> "t"
  )

  private val uploaded = """{"upload":{"result":"Success","filename":"Chart.png"}}"""

  private def error(code: String) = s"""{"errors":[{"code":"$code","text":"example"}]}"""

  private def warned(warnings: String) =
    s"""{"upload":{"result":"Warning","warnings":$warnings,"filekey":"1.png"}}"""

  /** A local file of three bytes with this extension. */
  private def file(extension: String = ".png"): String = {
    val path = Files.createTempFile("upload-spec", extension)
    Files.write(path, Array[Byte](1, 2, 3))
    path.toFile.deleteOnExit()
    path.toString
  }

  private def botAnswering(params: Map[String, String], replies: Reply*) =
    scriptedBot()((HttpStub.token("t").step +: replies.map(Step.api(params.toSeq*)(_)))*)

  "an upload" should {
    "send the file and its type, as a bot, with the given comment and text" in {
      val params = upload ++ Map("comment" -> "a chart", "text" -> "about it")
      val (bot, backend) = botAnswering(params, Reply.json(uploaded))

      bot
        .page("File:Chart.png")
        .upload(file(), Some("about it"), Some("a chart"))
        .await === "Success"

      val Seq(sent) = backend.sent.last.files
      (sent.name, sent.contentType, sent.size) === ("file", "image/png", 3)
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "name the type of other files" in {
      val types = Seq(".jpg" -> "image/jpeg", ".svg" -> "image/svg+xml", ".TIF" -> "image/tiff")
      forall(types) { case (extension, contentType) =>
        val (bot, backend) = botAnswering(upload, Reply.json(uploaded))
        bot.page("File:Chart.png").upload(file(extension)).await === "Success"
        backend.sent.last.files.map(_.contentType) === Vector(contentType)
      }
    }

    "ignore warnings when told to" in {
      val params = upload + ("ignorewarnings" -> "")
      val (bot, _) = botAnswering(params, Reply.json(uploaded))
      bot.page("File:Chart.png").upload(file(), ignoreWarnings = true).await === "Success"
    }

    "send the session's token of the time it is sent" in {
      def edit(token: String) = Map("action" -> "edit", "title" -> "Example", "token" -> token)
      val (bot, backend) = scriptedBot()(
        HttpStub.token("stale").step,
        HttpStub(edit("stale"), error("badtoken")).step,
        HttpStub.token("fresh").step,
        HttpStub(edit("fresh"), """{"edit":{"result":"Success"}}""").step,
        HttpStub(upload + ("token" -> "fresh"), uploaded).step
      )
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val busy = Promise[Unit]()
        (1 to 100).foreach(_ => WriteWatcher.submit("busy")(() => busy.future))
        val waiting = bot.page("File:Chart.png").upload(file())
        bot.post(MwReads.editResponseReads, edit(bot.token)).await === "Success"
        bot.token === "fresh"

        busy.success(())
        waiting.await === "Success"
        backend.assertExhausted() must not(throwA[Throwable])
      } finally WriteWatcher.reset()
    }
  }

  "a failed upload" should {
    "name the warnings of the wiki" in {
      val warnings = """{"exists":"Chart.png","duplicate":["A.png","B.png"],"odd":{"a":1}}"""
      val (bot, backend) = botAnswering(upload, Reply.json(warned(warnings)))

      bot.page("File:Chart.png").upload(file()).failed.await must beLike { case e: MwException =>
        e.code === "upload-warning"
        e.info === """exists: Chart.png; duplicate: A.png, B.png; odd: {"a":1}"""
      }
      backend.sent must haveSize(2)
    }

    "have the code of the wiki" in {
      val (bot, backend) = botAnswering(upload, Reply.json(error("fileexists-no-change")))
      bot.page("File:Chart.png").upload(file()).failed.await must beLike { case e: MwException =>
        e.code === "fileexists-no-change"
        e.toString must not(contain("token"))
      }
      backend.sent must haveSize(2)
    }

    "not be sent again when it may have been saved" in {
      val unknown =
        Seq(Reply.fail(new SocketException("reset")), Reply.status(503), Reply.json("<html>"))
      forall(unknown) { reply =>
        val (bot, backend) = botAnswering(upload, reply, Reply.json(uploaded))
        bot.page("File:Chart.png").upload(file()).failed.await
        backend.sent must haveSize(2)
      }
    }

    "be sent again while the wiki is busy, or with a new token" in {
      val (busy, sent) = botAnswering(upload, Reply.json(error("maxlag")), Reply.json(uploaded))
      busy.page("File:Chart.png").upload(file()).await === "Success"
      sent.sent must haveSize(3)

      val (bot, backend) = scriptedBot()(
        HttpStub.token("t").step,
        HttpStub(upload, error("badtoken")).step,
        HttpStub.token("fresh").step,
        HttpStub(upload + ("token" -> "fresh"), uploaded).step
      )
      bot.page("File:Chart.png").upload(file()).await === "Success"
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "be recorded, also when there is no such file" in {
      val (bot, backend) = scriptedBot()()
      WriteWatcher.reset()
      WriteWatcher.enable()
      try {
        val failure = bot.page("File:Chart.png").upload("no-such-file.png").failed.await
        failure must beAnInstanceOf[NoSuchFileException]
        WriteWatcher.recordedFailures.map(_._1) === Seq(s"upload $host / File:Chart.png")
        backend.sent must beEmpty
      } finally WriteWatcher.reset()
    }
  }

  "a bot that is not an MwBotImpl" should {
    def uploadThrough(answer: String) = {
      val (bot, posted) = postingBot(answer)
      (new PageQueryImplDsl(Right(Set("File:Chart.png")), bot).upload(file()), posted)
    }

    "upload through its postFile" in {
      val (result, posted) = uploadThrough(uploaded)
      result.await === "Success"
      posted() === Seq(upload)
    }

    "fail when the wiki warns" in {
      val (result, posted) = uploadThrough(warned("{}"))
      result.failed.await must beLike { case e: MwException => e.code === "upload-warning" }
      posted() must haveSize(1)
    }
  }
}
