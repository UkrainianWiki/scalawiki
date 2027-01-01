package org.scalawiki

import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.email._
import org.scalawiki.util.DryRun

trait ActionLibrary {

  def bot: MwBot

  def message(user: String, section: String, text: String) = {
    bot
      .page("User_talk:" + user)
      .edit(text, section = Some("new"), summary = Some(section))
  }

  /** Sends an email and waits for the answer. Like an edit, it is not sent again when it may have
    * gone out; in a dry run it is not sent, and no token is asked for.
    */
  def email(user: String, subject: String, text: String) = {
    val cmd = Action(
      EmailUser(
        Target(user),
        Subject(subject),
        Text(text),
        Token(if (DryRun.isEnabled) "" else bot.token)
      )
    )
    bot.await(bot.post(cmd.pairs.toMap))
  }

}
