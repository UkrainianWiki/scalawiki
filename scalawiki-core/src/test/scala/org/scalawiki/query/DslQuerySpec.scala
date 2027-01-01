package org.scalawiki.query

import org.mockito.ArgumentMatchers.any
import org.mockito.{IdiomaticMockito, Mockito}
import org.scalawiki.MwBot
import org.scalawiki.dto.MwException
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.query.{Query, TitlesParam}
import org.scalawiki.util.LogLines
import org.slf4j.LoggerFactory
import org.specs2.mutable.Specification
import play.api.libs.json.Json
import spray.util.pimpFuture

import scala.concurrent.Future

/** A bot of another project: it may define, or a mock of it may stub, no more than `post`. */
class DslQuerySpec extends Specification with IdiomaticMockito {

  private val action = Action(Query(TitlesParam(Seq("Example"))))

  private val answer = """{"query":{"pages":{"1":{"pageid":1,"ns":0,"title":"Example"}}}}"""

  /** `bot` with the log and the post that a query needs. */
  private def posting(bot: MwBot, result: Future[String]): MwBot = {
    Mockito.doReturn(LoggerFactory.getLogger(getClass)).when(bot).log
    Mockito.doReturn(result).when(bot).post(any[Map[String, String]]())
    bot
  }

  private def titles(bot: MwBot): Seq[String] =
    new DslQuery(action, bot).run().await.allPages.map(_.title).toSeq

  "DslQuery" should {
    "run on a Mockito mock that stubs only post" in {
      titles(posting(Mockito.mock(classOf[MwBot]), Future.successful(answer))) === Seq("Example")
    }

    "run on a mockito-scala mock that stubs only post" in {
      titles(posting(mock[MwBot], Future.successful(answer))) === Seq("Example")
    }

    "run on a bot that defines only post" in {
      // what is not stubbed is the trait's own code, as in a subclass
      val bot = Mockito.mock(classOf[MwBot], Mockito.CALLS_REAL_METHODS)
      posting(bot, Future.successful(answer))

      titles(bot) === Seq("Example")
      bot.json(Map.empty).await === Json.parse(answer)
    }

    "log the parameters of the action" in {
      val name = "DslQuerySpec.log"
      val bot = posting(Mockito.mock(classOf[MwBot]), Future.successful(answer))
      Mockito.doReturn(LoggerFactory.getLogger(name)).when(bot).log

      val lines = LogLines.events(name)(new DslQuery(action, bot).run().await)
        .map(_.getFormattedMessage)

      lines must haveSize(2)
      lines must contain(endWith(action.pairs.toString)).forall
    }

    "fail with the error that post fails with" in {
      val error = MwException("maxlag", "example")
      val bot = posting(Mockito.mock(classOf[MwBot]), Future.failed(error))

      new DslQuery(action, bot).run().failed.await must beTheSameAs(error)
    }

    "fail with the error in the body that post gives" in {
      val body = """{"error":{"code":"maxlag","info":"example"}}"""
      val bot = posting(Mockito.mock(classOf[MwBot]), Future.successful(body))

      new DslQuery(action, bot).run().await must throwA[MwException].like {
        case e: MwException => e.code === "maxlag"
      }
    }
  }
}
