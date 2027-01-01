package org.scalawiki

import org.scalawiki.dto.{MwException, Site}
import org.scalawiki.util.{HttpStub, LogLines, MockBotSpec, TestUtils}
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import ua.org.wikimedia.mediawiki4s.testkit.{Reply, ScriptedBackend, Step, TestSession}

import scala.concurrent.ExecutionContext.Implicits.global

class LoginSpec extends Specification with MockBotSpec {

  sequential

  val (user, password) = (TestSession.BotUser, TestSession.Password)
  val loginToken = TestSession.LoginToken

  val loginAction = Map(
    "action" -> "login",
    "lgname" -> user,
    "lgpassword" -> password,
    "lgtoken" -> loginToken
  )

  /** A login whose `action=login` is answered with the result. */
  def refused(result: String): Seq[HttpStub] = Seq(
    HttpStub.token(loginToken, "login"),
    HttpStub(loginAction, s"""{"login":{"result":"$result","reason":"example"}}""")
  )

  private val read = Map("action" -> "query", "titles" -> "Example")

  private val page =
    """{"query":{"pages":[{"pageid":1,"ns":0,"title":"Example"}]}}"""

  "login" should {
    "get token and login" in {
      val (bot, backend) = scriptedBot()(TestSession.login()*)

      bot.login(user, password).await === "Success"
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "return wrong password" in {
      getBot(refused("WrongPass")*).login(user, password).await === "WrongPass"
    }

    "throttler" in {
      getBot(refused("Throttled")*).login(user, password).await === "Throttled"
    }

    "leave the bot reading anonymously when it is refused" in {
      val steps = refused("WrongPass").map(_.step) :+
        HttpStub(read, page).step // no assert, no assertuser
      val (bot, backend) = scriptedBot()(steps*)

      bot.login(user, password).await === "WrongPass"
      bot.post(read).await must contain("Example")
      backend.sent.last.params.keySet must not(contain("assert"))
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "leave the bot reading anonymously when the wiki does not answer it" in {
      val down = Step.api("action" -> "query", "meta" -> "tokens", "type" -> "login")(
        Reply.status(503, "down")
      )
      val (bot, backend) = scriptedBot()(down, down, HttpStub(read, page).step)

      bot.login(user, password).await must throwA[MwException]
      bot.post(read).await must contain("Example")
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "assert the user, and not the bot right, on later reads" in {
      val asUser = Step.user((read + ("indexpageids" -> "1")).toSeq*)(Reply.json(page))
      val (bot, backend) = scriptedBot()((TestSession.login() :+ asUser)*)

      bot.login(user, password).await === "Success"
      bot.post(read).await must contain("Example")
      backend.sent.last.params("assert") === "user"
      backend.sent.flatMap(_.params.get("assert")) must not(contain("bot"))
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "refuse to create a bot whose login failed" in {
      val backend = ScriptedBackend.future(refused("WrongPass").map(_.step)*)

      MwBot.create(
        Site.host(host),
        Some(LoginInfoValue(user, password)),
        backend
      ) must throwA[MwException](s"login of $user failed: WrongPass")
    }

    "err503" in {
      val err = TestUtils.resourceAsString("/org/scalawiki/Wikimedia Error.html")
      val down = HttpStub.token("", "login").copy(response = err, status = 503)
      val bot = getBot(down, down)

      bot.login(user, password).await must throwA[MwException].like { case e: MwException =>
        e.code === "503"
        e.info must contain("Error: 503, Service Unavailable")
        e.toString must not(contain(password))
      }
    }

    "put no password in a log line" in {
      val lines = LogLines.of(classOf[MwBotImpl]) {
        getBot(refused("WrongPass")*).login(user, password).await
      }
      lines must contain(contain(s"$host login user: $user"))
      lines must contain(contain(s"$host login of $user failed: WrongPass (example)"))
      lines must not(contain(contain(password)))
      lines must not(contain(contain(loginToken)))
    }
  }
}
