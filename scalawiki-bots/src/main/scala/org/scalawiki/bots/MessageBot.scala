package org.scalawiki.bots

import java.time.{ZoneOffset, ZonedDateTime}

import com.typesafe.config.{Config, ConfigFactory}
import org.scalawiki.dto.{Namespace, Page, User}
import org.scalawiki.query.QueryLibrary
import org.scalawiki.time.TimeRange
import org.scalawiki.util.ConfigReads.optLocalDate
import org.scalawiki.util.Settled
import org.scalawiki.{ActionLibrary, MwBot}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration.Duration
import scala.concurrent.{Await, Future}
import scala.util.Try

case class Message(subject: String, body: String)

/** Send messages to users either via talk page or email
  *
  * @param conf
  *   configuration
  */
class MessageBot(val conf: Config) extends ActionLibrary with QueryLibrary {

  /** Mediawiki host, e.g. en.wikipedia.org
    */
  val host = conf.getString("host")

  /** Page that contains links to user pages of users we are going to notify
    */
  val userListPage = conf.getString("users.list")

  /** optional start and end of time range that user contributions are queried
    */
  val (start: Option[ZonedDateTime], end: Option[ZonedDateTime]) = (
    optLocalDate(conf, "users.start").map(_.atStartOfDay(ZoneOffset.UTC)),
    optLocalDate(conf, "users.end").map(_.atStartOfDay(ZoneOffset.UTC))
  )
  val range = TimeRange(start, end)

  /** Email message
    */
  val mail = readMessage("email")

  /** Talk page message
    */
  val talkPageMessage = readMessage("talk-page")

  private def readMessage(path: String): Message = {
    val message = conf.getConfig(path)
    Message(message.getString("subject"), message.getString("body"))
  }

  implicit lazy val bot: MwBot = MwBot.fromHost(host)

  /** Completes when every message is saved and every mail is sent, or has failed.
    *
    * @return
    *   the exit status of a program that did this: 1 if any of it failed, else 0
    */
  def run(): Future[Int] =
    fetchUsers(userListPage).flatMap(users => processUsers(users, conf))

  def fetchUsers(userListPage: String): Future[Iterable[User]] = {
    for {
      userPages <- bot.run(pageLinks(userListPage, Namespace.USER))
      userInfos <- bot.run(userProps(userPagesToUserNames(userPages)))
    } yield pagesToUsers(userInfos).collect { case u: User => u }
  }

  def processUsers(users: Iterable[User], conf: Config): Future[Int] = {

    val pages = users.map(u => userCreatedPages(u.name.get, range))
    val folded =
      Future.fold(pages)(Seq.empty[(String, Set[String])])(_ :+ _).map(_.toMap)
    folded.flatMap { createdPagesByUser =>

      val withContribution =
        users.filter(u => createdPagesByUser(u.name.get).nonEmpty)
      val (withEmail, withoutEmail) =
        withContribution.partition(_.emailable.getOrElse(false))

      logUsers(users, withEmail, withoutEmail)

      val mailedBefore = FileUtils.read("emails.txt")
      val userNames = withEmail.flatMap(_.name).toSet -- mailedBefore.toSet

      notifyUsers(withoutEmail, userNames)
    }
  }

  /** Completes when every message is saved and every mail is sent, or has failed.
    *
    * @return
    *   as [[run]]
    */
  def notifyUsers(toMessage: Iterable[User], toMail: Set[String]): Future[Int] = {
    val messages = messageUsers(toMessage, talkPageMessage)

    val mailed = mailUsers(toMail, mail)
    messages.map(messaged => math.max(messaged, mailed))
  }

  def logUsers(
      users: Iterable[User],
      withEmail: Iterable[User],
      withoutEmail: Iterable[User]
  ): Unit = {
    println("AllUsers: " + users.size)
    println("WithEmail: " + withEmail.size)
    println("WithoutEmail: " + withoutEmail.size)
  }

  def messageUsers(withoutEmail: Iterable[User], msg: Message): Future[Int] =
    Settled
      .traverse(withoutEmail.map(_.name.get))(message(_, msg.subject, msg.body))
      .map(Settled.report)

  /** Sends the mails one after another; a refused one is printed and does not stop the rest. */
  def mailUsers(toMail: Set[String], mail: Message): Int = {
    val results = toMail.toSeq.map { username =>
      val result = Try(email(username, mail.subject, mail.body.format(username)))
      result.foreach(answer => println(s" $username: $answer"))
      username -> result
    }
    Settled.report(results)
  }

  def userPagesToUserNames(pages: Iterable[Page]): Iterable[String] =
    pages.head.links.map(_.titleWithoutNs)

}

object MessageBot {

  def main(args: Array[String]): Unit = {
    val conf = ConfigFactory.load("flashmob.conf")

    val status = Await.result(new MessageBot(conf).run(), Duration.Inf)
    if (status != 0) System.exit(status)
  }
}
