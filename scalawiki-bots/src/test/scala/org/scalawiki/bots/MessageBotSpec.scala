package org.scalawiki.bot

import java.io.ByteArrayOutputStream
import java.nio.file.Files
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

  "the shipped flashmob.conf" should {
    // loaded only, never run: it is for the real wiki. The bot is lazy, so nothing is asked.
    def shipped(signature: String = "") =
      new MessageBot(
        ConfigFactory
          .parseString(s"email.signature = \"$signature\"")
          .withFallback(ConfigFactory.parseResources("flashmob.conf"))
          .resolve()
      )

    "be what the bot reads" in {
      val bot = new MessageBot(MessageBot.settings("resource:flashmob.conf").get)

      bot.host === "uk.wikipedia.org"
      bot.userListPage === "Вікіпедія:Вікіфлешмоб 2016/Сувеніри"
      bot.range === TimeRange(
        Some(ZonedDateTime.of(2016, 1, 13, 0, 0, 0, 0, ZoneOffset.UTC)),
        Some(ZonedDateTime.of(2016, 2, 1, 0, 0, 0, 0, ZoneOffset.UTC))
      )
      bot.talkPageMessage.subject === "Вікіфлешмоб 2016"
      bot.talkPageMessage.body must startWith("Доброго дня!\n\nДля того, щоб передати сувенір")
      bot.talkPageMessage.body must endWith("що Ви це зробили. Дякуємо! --~~~~")
      bot.mail.subject === "Вікіфлешмоб 2016"
      (bot.talkPageMessage.body + bot.mail.body) must not(contain("${"))
    }

    "give a letter with the name, the address of the form and the signature" in {
      val form = "https://docs.google.com/forms/d/" +
        "1wsZGdIWJkqEjJ145bauR1BIQSmX5ndSjL6COQn-sYQ0/viewform?c=0&w=1"

      shipped("100% ExampleOrg, %s %d").mailBody("Example$1 User") ===
        s"""Доброго дня, Example$$1 User!
           |
           |Будь ласка, вкажіть як краще Вам передати сувенір за участь у Вікіфлешмобі 2016,
           |заповнивши форму за посиланням - $form
           |
           |З повагою,
           |100% ExampleOrg, %s %d""".stripMargin
      shipped().mailBody("ExampleUser") must endWith("З повагою,\n")
    }
  }

  "MessageBot as a program" should {
    "do nothing but tell how it is called, without the name of its settings" in {
      forall(Seq(Seq(), Seq("one.conf", "two.conf"), Seq("no-such-settings.conf"))) { args =>
        val printed = new ByteArrayOutputStream
        val status = Console.withErr(printed)(MessageBot.start(args))
        status === 2
        printed.toString("UTF-8") must contain("MessageBot {settings}")
      }
    }

    "read its settings from the file of this name" in {
      val file = Files.createTempFile("message-bot", ".conf")
      try {
        Files.writeString(file, "host = \"wiki.example.org\"")
        MessageBot.settings(file.toString).map(_.getString("host")) === Some("wiki.example.org")
      } finally Files.delete(file)
    }

    "read a shipped resource only when asked for one" in {
      // the working directory of the tests has no such file
      MessageBot.settings("flashmob.conf") must beNone
      MessageBot.settings("resource:flashmob.conf") must beSome
      MessageBot.settings("resource:no-such-settings.conf") must beNone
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
