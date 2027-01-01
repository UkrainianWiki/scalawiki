package org.scalawiki.bots

import com.typesafe.config.{ConfigFactory, ConfigRenderOptions}
import org.scalawiki.container.{ContainerSpec, WikiContainer}
import play.api.libs.json.JsObject

import java.nio.file.Files
import scala.jdk.CollectionConverters._

/** [[MessageBot]] as a program: its own `main`, in a JVM of its own. */
class MessageBotContainerSpec extends ContainerSpec {

  /** An account that has made a page, as the bot asks of those it writes to. */
  private def author(name: String, email: String = ""): Unit = {
    val account = wiki.newAccount(name, group = "bot", email = email)
    now(wiki.bot(account).page(s"Page of $name").edit("text")) must beSaved
    ()
  }

  /** Runs the bot for those whose pages are linked on `list`. */
  private def run(list: String, users: Seq[String], mailedBefore: String = ""): BotProcess.Ended = {
    val pages = users.map("User:" + _)
    now(wiki.exampleBot.page(list).edit(pages.map(page => s"* [[$page]]").mkString("\n")))
    def links = (wiki.query("prop" -> "links", "titles" -> list, "pllimit" -> "max") \
      "query" \ "pages" \ 0 \ "links").asOpt[Seq[JsObject]].getOrElse(Nil)
    links.map(link => (link \ "title").as[String]).toSet must be_==(pages.toSet).eventually

    val settings = Map(
      // the system property goes before it
      "host" -> "wiki.example.org",
      "users.list" -> list,
      "users.start" -> "2020-01-01",
      "talk-page.subject" -> "Сувеніри",
      "talk-page.body" -> "Вкажіть пошту",
      "email.subject" -> "Лист про сувеніри",
      "email.body" -> "Доброго дня, %s!"
    )
    withTempDir("message-bot") { dir =>
      Files.writeString(dir.resolve("emails.txt"), mailedBefore)
      val conf = ConfigFactory.parseMap(settings.asJava).root.render(ConfigRenderOptions.concise)
      Files.writeString(dir.resolve("message-bot.conf"), conf)
      BotProcess.run(
        wiki,
        wiki.botAccount,
        dir,
        args = Seq("message-bot.conf"),
        settings = Map("host" -> WikiContainer.Host)
      )
    }
  }

  private def subjects(address: String) = wiki.mails(address).map(_.subject)

  "MessageBot as a program" should {
    "mail or message every author once, and end with status 0" in {
      author("ExampleMail one", "one@example.org")
      author("ExampleMail two", "two@example.org")
      author("ExampleMailed before", "before@example.org")
      author("ExampleTalk")
      wiki.newAccount("ExampleNo page", email = "nopage@example.org")

      val ended = run(
        "Authors, all well",
        Seq(
          "ExampleMail one",
          "ExampleMail two",
          "ExampleMailed before",
          "ExampleTalk",
          "ExampleNo page"
        ),
        mailedBefore = "ExampleMailed before"
      )

      ended.status aka ended.output must be_==(0)
      for ((number, name) <- Seq("one" -> "ExampleMail one", "two" -> "ExampleMail two")) {
        val Seq(mail) = wiki.mails(s"$number@example.org"): @unchecked
        mail.subject === "Лист про сувеніри"
        mail.body must startWith(s"Доброго дня, $name!")
        wiki.revisions(s"User talk:$name") must beEmpty
      }
      wiki.texts("User talk:ExampleTalk") === Seq("== Сувеніри ==\nВкажіть пошту")
      subjects("before@example.org") must beEmpty
      subjects("nopage@example.org") must beEmpty
      ended.output.contains(wiki.botAccount.password) must beFalse
    }

    "serve the others when one cannot be reached, and end with another status" in {
      // the wiki has an address, and the mail server refuses it
      author("ExampleFail mail", "refused@example.org")
      author("ExampleFail other", "other@example.org")

      val ended = run("Authors, one refused", Seq("ExampleFail mail", "ExampleFail other"))

      ended.status aka ended.output must be_==(1)
      subjects("refused@example.org") must beEmpty
      subjects("other@example.org") === Seq("Лист про сувеніри")
    }

    "end with another status when a message is not saved" in {
      author("ExampleClosed talk")
      author("ExampleOpen talk")
      val closed = "User talk:ExampleClosed talk"
      val protect = Map(
        "action" -> "protect",
        "title" -> closed,
        "protections" -> "create=sysop",
        "token" -> wiki.admin.token
      )
      now(wiki.admin.post(protect))

      val ended = run("Authors, one closed", Seq("ExampleClosed talk", "ExampleOpen talk"))

      ended.status aka ended.output must be_==(1)
      wiki.revisions(closed) must beEmpty
      wiki.sections("User talk:ExampleOpen talk") === Seq("Сувеніри")
    }
  }
}
