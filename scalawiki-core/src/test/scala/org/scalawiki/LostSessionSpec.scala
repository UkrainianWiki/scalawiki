package org.scalawiki

import org.scalawiki.dto.MwException
import org.scalawiki.util.{HttpStub, LogLines, MockBotSpec}
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import sttp.capabilities.Effect
import sttp.client4.wrappers.DelegateBackend
import sttp.client4.{Backend, GenericRequest, Response, StringBody}
import sttp.model.Uri
import ua.org.wikimedia.mediawiki4s.testkit.{Reply, ScriptedBackend, Step, TestSession}

import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.jdk.CollectionConverters._
import scala.util.Try

/** What a bot does when the wiki has ended its session. */
class LostSessionSpec extends Specification with MockBotSpec {

  // the examples read the log, which all bots share
  sequential

  private val (user, password) = (TestSession.BotUser, TestSession.Password)

  private val read = Map("action" -> "query", "titles" -> "Example")

  private val page =
    """{"query":{"pages":[{"pageid":1,"ns":0,"title":"Example"}]}}"""

  /** A wiki that answers by what a request asks, in any order.
    *
    * @param logins
    *   the answers to `action=login`, one after another
    */
  private class FakeWiki(logins: (FakeWiki => Future[Reply])*)
      extends DelegateBackend[Future, Any](ScriptedBackend.future())
      with Backend[Future] {

    @volatile var hasSession = false
    @volatile var loginIsDown = false

    private val answers = new ConcurrentLinkedQueue(logins.asJava)
    private val requests = new ConcurrentLinkedQueue[Map[String, String]]()

    def sent: Seq[Map[String, String]] = requests.asScala.toSeq

    def sentLogins: Int = sent.count(_("action") == "login")

    override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] = {
      val form = request.body match {
        case StringBody(text, _, _) => Uri.unsafeParse(s"https://$host/?$text").params.toMap
        case _                      => Map.empty
      }
      val params = request.uri.params.toMap ++ form
      requests.add(params)
      answer(params).flatMap(reply => ScriptedBackend.future(Step(params, reply)).send(request))
    }

    private def answer(params: Map[String, String]): Future[Reply] =
      if (params("action") == "login") answers.poll()(this)
      else if (loginIsDown && params.get("type").contains("login"))
        Future.successful(Reply.status(503, "down"))
      else if (params.get("type").contains("login"))
        Future.successful(HttpStub.token(TestSession.LoginToken, "login").step.reply)
      else if (params.contains("assert") && !hasSession)
        Future.successful(
          Reply.json("""{"errors":[{"code":"assertuserfailed","text":"not logged in"}]}""")
        )
      else if (params.get("meta").contains("userinfo"))
        Future.successful(Reply.json(TestSession.userInfoJson()))
      else Future.successful(Reply.json(page))
  }

  private val refusal =
    Reply.json("""{"login":{"result":"Throttled","reason":"wait a little"}}""")

  private def refused(wiki: FakeWiki): Future[Reply] = Future.successful(refusal)

  private def accepted(wiki: FakeWiki): Future[Reply] = {
    wiki.hasSession = true
    Future.successful(TestSession.login()(1).reply)
  }

  /** A bot that was logged in, and whose session the wiki has ended since. The other logins are
    * answered as `later` says.
    */
  private def lost(later: (FakeWiki => Future[Reply])*): (MwBotImpl, FakeWiki) = {
    val wiki = new FakeWiki((accepted(_)) +: later*)
    val bot = new MwBotImpl(host, wiki, testConfig(_).copy(anonymousWrites = false))
    bot.login(user, password).await === "Success"
    wiki.hasSession = false
    (bot, wiki)
  }

  private def codeOf(answer: Future[Any]): String =
    Try(answer.await).failed.toOption.collect { case e: MwException => e.code }.getOrElse("")

  private def warnings(body: => Any): Seq[String] =
    LogLines
      .events(classOf[MwBotImpl].getName)(body)
      .filter(_.getLevel.toString == "WARN")
      .map(_.getFormattedMessage)

  "a bot whose session the wiki has ended" should {

    "log in again and repeat the request" in {
      val (bot, wiki) = lost(accepted)

      bot.post(read).await === page
      wiki.sent.last("assertuser") === "ExampleAdmin"
      wiki.sentLogins === 2
    }

    "go on anonymously when the new login is refused" in {
      val (bot, wiki) = lost(refused)

      val warned = warnings(codeOf(bot.post(read)) === "login-Throttled")
      warned.size === 1
      warned.head must contain(host)
      warned.head must contain("no longer logged in: Throttled (wait a little)")
      warned.head must not(contain(password))
      warned.head must not(contain(TestSession.LoginToken))

      bot.post(read).await === page
      bot.get(read).await === page
      wiki.sent.takeRight(2).flatMap(_.keys) must not(contain(startWith("assert")))
      wiki.sentLogins === 2
    }

    "go on anonymously when the request for a token met the refusal" in {
      val (bot, _) = lost(refused)

      Try(bot.token) must beAFailedTry.like { case e: MwException =>
        e.code === "login-Throttled"
      }
      bot.post(read).await === page
    }

    "send no write after a refused new login, until it is logged in" in {
      val (bot, wiki) = lost(refused, accepted)
      codeOf(bot.post(read)) === "login-Throttled"

      val before = wiki.sent.size
      bot.page("Example").edit("text").await must throwA[IllegalStateException]
      bot.post(read + ("token" -> "t")).await must throwA[IllegalStateException]
      wiki.sent.size === before

      bot.login(user, password).await === "Success"
      bot.post(read).await === page
      wiki.sent.last("assertuser") === "ExampleAdmin"
    }

    "end every request that is in flight, with one new login and one warning" in {
      val answer = Promise[Reply]()
      val (bot, wiki) = lost(_ => answer.future)

      val warned = warnings {
        val answers = Seq.fill(6)(bot.post(read))
        answer.success(refusal)
        val codes = answers.map(codeOf)
        codes.count(_ == "login-Throttled") === 1
        bot.post(read).await === page
      }
      warned.count(_.contains("no longer logged in")) === 1
      wiki.sentLogins === 2
    }

    "keep a login that the program made meanwhile" in {
      val answer = Promise[Reply]()
      val asked = Promise[Unit]()
      val (bot, wiki) = lost(
        _ => { asked.success(()); answer.future },
        accepted
      )

      val warned = warnings {
        val first = bot.post(read)
        asked.future.await
        val login = bot.login(user, password)
        answer.success(refusal)
        login.await === "Success"
        codeOf(first) === "login-Throttled"
      }
      warned.filter(_.contains("no longer logged in")) must beEmpty

      bot.post(read).await === page
      wiki.sent.last("assertuser") === "ExampleAdmin"
      wiki.sentLogins === 3
    }

    "log in with the next request when the wiki was down for the first" in {
      val (bot, wiki) = lost(accepted)

      wiki.loginIsDown = true
      warnings(codeOf(bot.post(read)) === "503").filter(_.contains("logged in")) must beEmpty

      wiki.loginIsDown = false
      bot.post(read).await === page
      wiki.sent.last("assertuser") === "ExampleAdmin"
      wiki.sentLogins === 2
    }
  }
}
