package org.scalawiki

import org.scalawiki.dto.MwException
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.email._
import org.scalawiki.util.DryRun
import play.api.libs.json.Json

trait ActionLibrary {

  def bot: MwBot

  def message(user: String, section: String, text: String) = {
    bot
      .page("User_talk:" + user)
      .edit(text, section = Some("new"), summary = Some(section))
  }

  /** Sends an email and waits for the answer. Like an edit, it is not sent again when it may have
    * gone out. In a dry run, whatever the bot, nothing is sent and no token is asked for; then the
    * answer is `{"dryrun":{"action":"emailuser"}}`.
    *
    * A mail that the wiki could not hand over fails too, with an [[MwException]]: the wiki tells of
    * it in an answer that is no error of the API, with the result `Failure`.
    */
  def email(user: String, subject: String, text: String): String =
    if (DryRun.isEnabled) Json.stringify(MwBot.notSent("emailuser", bot))
    else {
      val cmd = Action(EmailUser(Target(user), Subject(subject), Text(text), Token(bot.token)))
      val answer = bot.await(bot.post(cmd.pairs.toMap))
      val mailed = Json.parse(answer) \ "emailuser"
      if ((mailed \ "result").asOpt[String].contains("Failure")) {
        val error = mailed \ "errors" \ 0
        throw MwException(
          (error \ "code").asOpt[String].getOrElse("email-failure"),
          (error \ "text").asOpt[String].getOrElse(answer),
          Map("action" -> "emailuser", "target" -> user)
        )
      }
      answer
    }

}
