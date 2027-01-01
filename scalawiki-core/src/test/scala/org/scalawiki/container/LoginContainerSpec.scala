package org.scalawiki.container

class LoginContainerSpec extends ContainerSpec {

  "a login" should {
    "succeed with a bot password" in {
      val bot = wiki.anonymous()
      now(bot.login(wiki.botAccount.login, wiki.botAccount.password)) must beSaved
      now(bot.page("Login bot").edit("text")) must beSaved
      wiki.revisions("Login bot").map(_.user) === Seq("ExampleBot")
    }

    "leave the bot reading anonymously when it is refused, and its writes failing" in {
      now(wiki.exampleBot.page("Login refused").edit("text"))
      val bot = wiki.anonymous()

      now(bot.login(wiki.botAccount.login, "no-such-password")) !== "Success"

      now(bot.pageText("Login refused")) === "text"
      now(bot.page("Login refused").revisions(Set.empty[Int], Set("content"), limit = None))
        .flatMap(_.text) === Seq("text")
      now(bot.page("Login refused").edit("other")) must throwAn[IllegalStateException]
      wiki.texts("Login refused") === Seq("text")
    }

    "let an account without the bot right read, and refuse its edits and uploads" in {
      now(wiki.exampleBot.page("Login no right").edit("text"))
      val bot = wiki.bot(wiki.userAccount)

      now(bot.pageText("Login no right")) === "text"
      bot.page("Login no right").edit("other") must failWith("assertbotfailed")
      bot.page("Login no right.png").upload(png(1).toString) must failWith("assertbotfailed")
      wiki.texts("Login no right") === Seq("text")
      wiki.files("Login no right.png") must beEmpty
    }
  }
}
