package org.scalawiki.bot

import java.time.{ZoneOffset, ZonedDateTime}

import com.typesafe.config.ConfigFactory
import org.scalawiki.MwBot
import org.scalawiki.bots.{Message, MessageBot}
import org.scalawiki.dto.User
import org.scalawiki.time.TimeRange
import org.scalawiki.util.{HttpStub, MockBotSpec}
import org.specs2.mutable.Specification
import spray.util.pimpFuture

import scala.concurrent.{Future, Promise}

class MessageBotSpec extends Specification with MockBotSpec {

  val cfgStr =
    """message = {
         host = "uk.wikipedia.org"
         users = {
           list = "Wikipedia:User signatures"
           start = "2016-01-29"
           end = "2016-02-01"
         }
         talk-page = {
           subject = "talk page subject"
           body = "talk page body"
         }
         email = {
           subject = "mail subject"
           body = "mail body"
         }
       }"""

  val defaultConfig = ConfigFactory.parseString(cfgStr).getConfig("message")

  "configs" should {
    "read fully" in {

      val bot = new MessageBot(defaultConfig)

      bot.host === "uk.wikipedia.org"
      bot.userListPage === "Wikipedia:User signatures"
      bot.range === TimeRange(
        Some(ZonedDateTime.of(2016, 1, 29, 0, 0, 0, 0, ZoneOffset.UTC)),
        Some(ZonedDateTime.of(2016, 2, 1, 0, 0, 0, 0, ZoneOffset.UTC))
      )

      bot.talkPageMessage === Message("talk page subject", "talk page body")
      bot.mail === Message("mail subject", "mail body")
    }

    "read no end in time range" in {

      val config = defaultConfig.withoutPath("users.end")

      val bot = new MessageBot(config)

      bot.range === TimeRange(
        Some(ZonedDateTime.of(2016, 1, 29, 0, 0, 0, 0, ZoneOffset.UTC)),
        None
      )
    }

  }

  "notifyUsers" should {
    "send the other mails when one is refused, wait for the messages, and tell of the failure" in {
      def emailUser(user: String) =
        Map(
          "action" -> "emailuser",
          "target" -> user,
          "subject" -> "mail subject",
          "text" -> "mail body",
          "token" -> "cafebabe"
        )
      val refusal = """{"errors":[{"code":"usermaildisabled","text":"no mail"}]}"""
      val (wikiBot, backend) = scriptedBot()(
        HttpStub.token("cafebabe").step,
        HttpStub(emailUser("ExampleUser"), refusal).step,
        HttpStub(emailUser("ExampleUser2"), """{"emailuser":{"result":"Success"}}""").step
      )
      val messages = Promise[Int]()
      val messageBot = new MessageBot(defaultConfig) {
        override implicit lazy val bot: MwBot = wikiBot
        override def messageUsers(users: Iterable[User], msg: Message): Future[Int] =
          messages.future
      }

      val notified = messageBot.notifyUsers(Nil, Set("ExampleUser", "ExampleUser2"))

      backend.assertExhausted() must not(throwA[Throwable])
      notified.isCompleted must beFalse
      messages.success(0)
      notified.await === 1
    }
  }
}
