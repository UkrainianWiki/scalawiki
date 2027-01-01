package org.scalawiki

import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito
import org.scalawiki.dto.MwException
import org.scalawiki.util._
import org.specs2.mutable.Specification
import ua.org.wikimedia.mediawiki4s.testkit.{Reply, ScriptedBackend, Step}

import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.TimeoutException
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

class EmailSpec extends Specification with MockBotSpec {

  // an example switches on the dry run, which all bots share
  sequential

  private val email = Map(
    "action" -> "emailuser",
    "target" -> "ExampleUser",
    "subject" -> "subject",
    "text" -> "text",
    "token" -> "t"
  )

  private val mailed = """{"emailuser":{"result":"Success"}}"""

  private def send(mailBot: MwBot): String =
    new ActionLibrary { def bot: MwBot = mailBot }.email("ExampleUser", "subject", "text")

  "an email" should {
    "be sent with the session's token" in {
      send(getBot(HttpStub.token("t"), HttpStub(email, mailed))) === mailed
    }

    "fail with the code of the wiki" in {
      val refused = """{"errors":[{"code":"usermaildisabled","text":"no mail"}]}"""
      send(getBot(HttpStub.token("t"), HttpStub(email, refused))) must throwA[MwException].like {
        case e: MwException => e.code === "usermaildisabled"
      }
    }

    "fail when the wiki could not hand it over" in {
      val failed = """{"emailuser":{"result":"Failure",
                     |"errors":[{"code":"php-mail-error","text":"no server"}]}}""".stripMargin
      send(getBot(HttpStub.token("t"), HttpStub(email, failed))) must throwA[MwException].like {
        case e: MwException => (e.code, e.info) === ("php-mail-error", "no server")
      }
    }

    "be waited for longer than the bot waits, since it goes out all the same" in {
      val backend = ScriptedBackend.future(HttpStub(email, mailed).step)
      // the turn of this mail comes after the time that `await` gives a request
      val busy = new MwBotImpl(host, backend, testConfig(_)) {
        override def token: String = "t"
        override def await[T](future: Future[T]): T = throw new TimeoutException("too long")
      }
      send(busy) === mailed
    }

    "not be sent again when it may have gone out" in {
      val unknown =
        Seq(Reply.fail(new SocketException("reset")), Reply.status(503), Reply.json("<html>"))
      forall(unknown) { reply =>
        val step = Step.api(email.toSeq*)(reply)
        val (bot, backend) = scriptedBot()(HttpStub.token("t").step, step, step)
        send(bot) must throwA[Exception]
        backend.sent must haveSize(2)
      }
    }

    "ask for no token in a dry run, which does not send it" in {
      DryRun.enable(Files.createTempDirectory("email-spec").toString)
      try {
        val (bot, backend) = scriptedBot()()
        send(bot) === """{"dryrun":{"action":"emailuser"}}"""
        DryRun.skippedCount === 1L
        backend.sent must beEmpty
      } finally DryRun.reset()
    }

    "not be sent in a dry run by a bot that is not an MwBotImpl either" in {
      DryRun.enable(Files.createTempDirectory("email-spec").toString)
      try {
        val (bot, _) = postingBot(mailed)
        send(bot) === """{"dryrun":{"action":"emailuser"}}"""
        DryRun.skippedCount === 1L
        Mockito.verify(bot, Mockito.never()).token
        Mockito.verify(bot, Mockito.never()).post(any[Map[String, String]]())
        ok
      } finally DryRun.reset()
    }
  }
}
