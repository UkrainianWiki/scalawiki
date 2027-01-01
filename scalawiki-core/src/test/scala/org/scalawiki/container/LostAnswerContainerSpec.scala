package org.scalawiki.container

import org.scalawiki.transport.JavaBackend
import org.scalawiki.{ActionLibrary, MwBot, MwBotImpl}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._

/** The worst that can happen to a write: the wiki saves it, and the bot never hears of it. If the
  * bot sent it again, a message would be posted twice and a later edit of someone else undone.
  */
class LostAnswerContainerSpec extends ContainerSpec {
  import LosingProxy._

  /** How long the bot waits for an answer that is withheld. */
  private val Deadline = 5.seconds

  /** Runs `write`, which must fail, with a bot whose answers to `action` are lost.
    *
    * @return
    *   how many times the bot sent it
    */
  private def timesSent(action: String, loss: Loss)(write: MwBotImpl => Any): Int = {
    val proxy = new LosingProxy(wiki.port, Some(action), loss)
    try {
      val bot = wiki.bot(wiki.botAccount, proxy.port, JavaBackend(Deadline))
      write(bot) must throwAn[Exception]
      now(proxy.answerLost)
      proxy.requests(action).size
    } finally proxy.close()
  }

  private def library(mwBot: MwBot) = new ActionLibrary { def bot: MwBot = mwBot }

  for ((loss, name) <- Seq(Drop -> "dropped", Withhold -> "withheld"))
    s"a write whose answer is $name" should {
      "be sent once, when it is an edit" in {
        val title = s"Lost edit, $name"
        now(wiki.exampleBot.page(title).edit("before"))

        timesSent("edit", loss)(bot => now(bot.page(title).edit("after"))) === 1
        wiki.texts(title) === Seq("after", "before")
      }

      "be sent once, when it is a message" in {
        val user = s"ExampleLost $name"

        timesSent("edit", loss)(bot => now(library(bot).message(user, "topic", "text"))) === 1
        wiki.revisions(s"User talk:$user") must haveSize(1)
        wiki.sections(s"User talk:$user") === Seq("topic")
      }

      "be sent once, when it is an email" in {
        val address = s"$name@example.org"
        wiki.newAccount(s"ExampleMail $name", email = address)

        timesSent("emailuser", loss)(library(_).email(s"ExampleMail $name", "topic", "text")) === 1
        wiki.mails(address).map(_.subject) === Seq("topic")
      }
    }
}
