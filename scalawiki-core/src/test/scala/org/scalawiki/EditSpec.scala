package org.scalawiki

import org.scalawiki.dto.{MwException, Site}
import org.scalawiki.query.PageQueryImplDsl
import org.scalawiki.transport.JavaBackend
import org.scalawiki.util.StallingServer.{Drop, KeepOpen, StallBeforeHead, StallInBody}
import org.scalawiki.util._
import org.specs2.mutable.Specification
import spray.util.pimpFuture
import sttp.client4.SttpClientException
import ua.org.wikimedia.mediawiki4s.testkit.{Reply, ScriptedBackend, Step, TestSession}

import java.net.{ConnectException, SocketException}
import java.nio.file.Files
import java.time.{ZoneOffset, ZonedDateTime}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._
import scala.concurrent.{Future, Promise}

class EditSpec extends Specification with MockBotSpec {

  // some examples switch on what all bots share: the log, the write watcher, the dry run
  sequential

  private implicit val patience: Duration = 10.seconds

  private val edit = Map(
    "action" -> "edit",
    "title" -> "pageTitle",
    "text" -> "pageText",
    "summary" -> "editsummary",
    "bot" -> "",
    "assert" -> "bot"
  )

  private def withToken(token: String) = edit + ("token" -> token)

  private val saved =
    """{"edit":{"result":"Success","pageid":1776370,"title":"pageTitle",
      |"contentmodel":"wikitext","oldrevid":1,"newrevid":2,
      |"newtimestamp":"2024-01-01T00:00:00Z"}}""".stripMargin

  private val unchanged =
    """{"edit":{"result":"Success","pageid":1776370,"title":"pageTitle",
      |"contentmodel":"wikitext","nochange":true}}""".stripMargin

  private def error(code: String) = s"""{"errors":[{"code":"$code","text":"example"}]}"""

  private def save(bot: MwBot): Future[Any] =
    bot.page("pageTitle").edit("pageText", Some("editsummary"))

  /** A bot whose edits with the token `t` get these replies, and how often it has sent one. */
  private def botAnswering(replies: Reply*): (MwBot, () => Int) = {
    val edits = replies.map(Step.api(withToken("t").toSeq*)(_))
    val (bot, backend) = scriptedBot()((HttpStub.token("t").step +: edits)*)
    (bot, () => editsOf(backend))
  }

  /** As an extension refuses an edit: the result, and why. */
  private val refusal =
    """{"edit":{"result":"Failure","code":"example-code",
      |"captcha":{"type":"image","id":"7","edittoken":"cafebabe"},
      |"text":"pageText"}}""".stripMargin

  private def namesTheCaptcha(e: MwException) = {
    e.code === "edit-failure"
    e.info must startWith("action=edit answered result=Failure")
    e.info must contain("example-code")
    e.info must contain(""""captcha":{"type":"image","id":"7"""")
    e.toString must not(contain("cafebabe"))
    e.toString must not(contain("pageText"))
  }

  private def editsOf(backend: ScriptedBackend[Future]): Int =
    backend.sent.count(_.params.get("action").contains("edit"))

  private def mwError(failed: Future[?]): MwException = failed.failed.await match {
    case e: MwException => e
    case other          => throw new AssertionError("not an MwException", other)
  }

  "an edit" should {
    "send the page, the text, the summary and the session's token, as a bot" in {
      val bot = getBot(HttpStub.token("t"), HttpStub(withToken("t"), saved))
      save(bot).await must beEqualTo("Success")
    }

    "send the section and what its base was" in {
      val base = ZonedDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)
      val stub = HttpStub(
        withToken("t") ++ Map(
          "section" -> "2",
          "basetimestamp" -> "2024-01-01T00:00:00Z",
          "baserevid" -> "11",
          "starttimestamp" -> "2024-01-01T01:00:00Z"
        ),
        saved
      )
      getBot(HttpStub.token("t"), stub)
        .page("pageTitle")
        .edit(
          "pageText",
          Some("editsummary"),
          section = Some("2"),
          basetimestamp = Some(base),
          baseRevId = Some(11),
          startTimestamp = Some(base.plusHours(1))
        )
        .await must beEqualTo("Success")
    }

    "send the id of a page given by its id" in {
      val params = Map(
        "action" -> "edit",
        "pageid" -> "7",
        "text" -> "pageText",
        "bot" -> "",
        "assert" -> "bot",
        "token" -> "t"
      )
      getBot(HttpStub.token("t"), HttpStub(params, saved))
        .page(7L)
        .edit("pageText")
        .await must beEqualTo("Success")
    }

    "send a token that is given, and ask for none" in {
      forall(Seq(false, true)) { multi =>
        getBot(HttpStub(withToken("given"), saved))
          .page("pageTitle")
          .edit("pageText", Some("editsummary"), token = Some("given"), multi = multi)
          .await must beEqualTo("Success")
      }
    }

    "assert the bot right also after a login" in {
      val sent = Step.write((edit - "summary").toSeq*)(Reply.json(saved)).withoutUser
      val (bot, backend) =
        scriptedBot()((TestSession.login() ++ Seq(TestSession.csrf(), sent))*)
      bot.login(TestSession.BotUser, TestSession.Password).await

      bot.page("pageTitle").edit("pageText").await must beEqualTo("Success")
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "empty a page with a Cyrillic title" in {
      val title = "Вікіпедія:Приклад/Їжак"
      val params = Map(
        "action" -> "edit",
        "title" -> title,
        "text" -> "",
        "bot" -> "",
        "assert" -> "bot",
        "token" -> "t"
      )
      getBot(HttpStub.token("t"), HttpStub(params, saved))
        .page(title)
        .edit("")
        .await must beEqualTo("Success")

      val dir = Files.createTempDirectory("edit-spec")
      DryRun.enable(dir.toString)
      try {
        getBot().page(title).edit("").await must beEqualTo("Success")
        val file = dir.resolve(host).resolve("Вікіпедія_Приклад_Їжак.wiki")
        Files.exists(file) must beTrue
        Files.size(file) === 0L
      } finally DryRun.reset()
    }

    "succeed when it changes nothing" in {
      val (bot, sent) = botAnswering(Reply.json(unchanged))
      save(bot).await must beEqualTo("Success")
      sent() === 1
    }

    "not be sent without a login" in {
      val (bot, backend) = scriptedBot(testConfig(_).copy(anonymousWrites = false))()
      save(bot).await must throwA[IllegalStateException]("needs a login")
      backend.sent must beEmpty
    }
  }

  "a refused edit" should {
    "fail at once on a conflict" in {
      forall(Seq("editconflict", "pagedeleted", "articleexists")) { code =>
        val (bot, sent) = botAnswering(Reply.json(error(code)))
        val e = mwError(save(bot))
        e.code === code
        e.conflict must beTrue
        sent() === 1
      }
    }

    "fail at once with the code and the text of the wiki" in {
      forall(Seq("protectedpage", "blocked", "spamblacklist", "abusefilter-disallowed", "other")) {
        code =>
          val (bot, sent) = botAnswering(Reply.json(error(code)))
          val e = mwError(save(bot))
          (e.code, e.info) === (code, "example")
          sent() === 1
      }
    }

    "fail at once when the result is not Success" in {
      val (bot, sent) = botAnswering(Reply.json("""{"edit":{"result":"Failure"}}"""))
      val e = mwError(save(bot))
      e.code === "edit-failure"
      e.info must contain("Failure")
      sent() === 1
    }

    "name what else the wiki said, but neither a token nor a text" in {
      val (bot, _) = botAnswering(Reply.json(refusal))
      namesTheCaptcha(mwError(save(bot)))
    }

    "be sent again with a new token, once" in {
      val (bot, backend) = scriptedBot()(
        HttpStub.token("stale").step,
        HttpStub(withToken("stale"), error("badtoken")).step,
        HttpStub.token("fresh").step,
        HttpStub(withToken("fresh"), saved).step
      )
      save(bot).await must beEqualTo("Success")
      backend.sent must haveSize(4)
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "fail when the new token is refused too" in {
      val (bot, backend) = scriptedBot()(
        HttpStub.token("stale").step,
        HttpStub(withToken("stale"), error("badtoken")).step,
        HttpStub.token("fresh").step,
        HttpStub(withToken("fresh"), error("badtoken")).step
      )
      mwError(save(bot)).code === "badtoken"
      editsOf(backend) === 2
      backend.firstMismatch must beNone
    }

    "fail when a token that was given is refused" in {
      val (bot, backend) = scriptedBot()(HttpStub(withToken("given"), error("badtoken")).step)
      val failed =
        bot.page("pageTitle").edit("pageText", Some("editsummary"), token = Some("given"))
      mwError(failed).code === "badtoken"
      backend.sent must haveSize(1)
    }

    "be sent again while the wiki is busy" in {
      val busy = Seq("maxlag", "readonly", "ratelimited").map(code => Reply.json(error(code))) :+
        Reply.status(429)
      forall(busy) { reply =>
        val (bot, sent) = botAnswering(reply, Reply.json(saved))
        save(bot).await must beEqualTo("Success")
        sent() === 2
      }
    }

    "fail with the wiki's code when the attempts end" in {
      val busy = Seq("maxlag", "readonly", "ratelimited")
        .map(code => code -> Reply.json(error(code))) :+ ("429" -> Reply.status(429))
      forall(busy) { case (code, reply) =>
        val (bot, sent) = botAnswering(reply, reply)
        mwError(save(bot)).code === code
        sent() === 2
      }
    }

    "show neither its token nor its text" in {
      val lines = LogLines.of(classOf[MwBotImpl]) {
        val (bot, _) = scriptedBot()(
          HttpStub.token("cafebabe").step,
          HttpStub(withToken("cafebabe"), error("protectedpage")).step
        )
        val e = mwError(save(bot))
        e.params("title") === "pageTitle"
        e.toString must not(contain("cafebabe"))
        e.toString must not(contain("pageText"))
      }
      lines must contain(contain("edit page"))
      lines must not(contain(contain("cafebabe")))
    }
  }

  "an edit that never left" should {
    "be sent again" in {
      val (bot, sent) =
        botAnswering(Reply.fail(new ConnectException("refused")), Reply.json(saved))
      save(bot).await must beEqualTo("Success")
      sent() === 2
    }

    "fail when the attempts end" in {
      val refused = Reply.fail(new ConnectException("refused"))
      val (bot, sent) = botAnswering(refused, refused)
      val failure = save(bot).failed.await // once: the matcher may evaluate its value twice
      failure.getCause must beAnInstanceOf[SttpClientException.ConnectException]
      sent() === 2
    }
  }

  "an edit that may have been saved" should {
    val unknown = Seq(
      "lost connection" -> Reply.fail(new SocketException("reset")),
      "HTTP 500" -> Reply.status(500, "error"),
      "HTTP 502" -> Reply.status(502, "error"),
      "HTTP 503" -> Reply.status(503, "error"),
      "HTTP 504" -> Reply.status(504, "error"),
      "an answer that is not JSON" -> Reply.json("<html></html>"),
      "a Success without its revision" -> Reply.json("""{"edit":{"result":"Success"}}"""),
      "a database error" -> Reply.json(error("internal_api_error_DBQueryError"))
    )

    "fail and not be sent again" in {
      forall(unknown) { case (_, reply) =>
        val (bot, sent) = botAnswering(reply, Reply.json(saved))
        save(bot).failed.await must beLike {
          case e: MwException => e.conflict must beFalse
          case _              => ok
        }
        sent() === 1
      }
    }

    "not post a message twice" in {
      val message = Map(
        "action" -> "edit",
        "title" -> "User talk:ExampleUser",
        "text" -> "pageText",
        "summary" -> "subject",
        "section" -> "new",
        "bot" -> "",
        "assert" -> "bot",
        "token" -> "t"
      )
      forall(unknown) { case (_, reply) =>
        val step = Step.api(message.toSeq*)(reply)
        val (wikiBot, backend) = scriptedBot()(HttpStub.token("t").step, step, step)
        val library = new ActionLibrary { def bot: MwBot = wikiBot }
        library.message("ExampleUser", "subject", "pageText").failed.await
        editsOf(backend) === 1
        backend.firstMismatch must beNone
      }
    }

    val token = KeepOpen("""{"query":{"tokens":{"csrftoken":"t"}}}""")
    val sections = Seq(None, Some("new"))

    def overHttp(reply: StallingServer.Reply, section: Option[String]) = {
      val server = new StallingServer(token, reply)
      try {
        val site = Site.host("localhost", "http", Some(server.port))
        val bot = new MwBotImpl(site, JavaBackend(1.second), testConfig(_))
        val failure = bot.page("Example").edit("text", section = section).failed.await
        (failure, server.requests, server.connections)
      } finally server.close()
    }

    "be sent once over HTTP when its answer stalls" in {
      forall(for { s <- sections; r <- Seq(StallBeforeHead, StallInBody) } yield (s, r)) {
        case (section, reply) =>
          val (failure, requests, _) = overHttp(reply, section)
          failure must beAnInstanceOf[SttpClientException.TimeoutException]
          requests === 2 // the token and the edit
      }
    }

    "be sent once over HTTP when its connection, used before, is dropped" in {
      forall(sections) { section =>
        val (failure, requests, connections) = overHttp(Drop, section)
        failure must beAnInstanceOf[SttpClientException]
        requests === 2
        connections === 1
      }
    }
  }

  "the write watcher" should {
    def watched[T](body: => T): T = {
      WriteWatcher.reset()
      WriteWatcher.enable()
      try body
      finally WriteWatcher.reset()
    }

    "count an edit and record its failure, once" in watched {
      val (bot, _) = botAnswering(Reply.json(saved), Reply.status(500, "error"))
      save(bot).await
      save(bot).failed.await

      WriteWatcher.completedCount === 2L
      WriteWatcher.recordedFailures.map(_._1) === Seq(s"edit $host / Title(pageTitle)")
    }

    "not record a conflict" in watched {
      val (bot, _) = botAnswering(Reply.json(error("editconflict")))
      save(bot).failed.await
      WriteWatcher.completedCount === 1L
      WriteWatcher.recordedFailures must beEmpty
    }

    "not send a waiting edit when a dry run begins" in watched {
      val (bot, backend) = scriptedBot()()
      val busy = Promise[Unit]()
      (1 to 100).foreach(_ => WriteWatcher.submit("busy")(() => busy.future))
      val waiting = save(bot)
      DryRun.enable(Files.createTempDirectory("edit-spec").toString)
      try {
        busy.success(())
        waiting.await must beEqualTo("Success")
        DryRun.skippedCount === 1L
        backend.sent must beEmpty
      } finally DryRun.reset()
    }
  }

  "a bot that is not an MwBotImpl" should {
    "edit through its post, once" in {
      val (bot, posted) = postingBot(saved)
      new PageQueryImplDsl(Right(Set("pageTitle")), bot)
        .edit("pageText", Some("editsummary"), section = Some("new"), multi = true)
        .await must beEqualTo("Success")
      posted().map(_ - "bot") === Seq((edit - "bot") ++ Map("section" -> "new", "token" -> "t"))
    }

    "fail, once, when the result is not Success" in {
      val (bot, posted) = postingBot("""{"edit":{"result":"Failure"}}""")
      val failed = new PageQueryImplDsl(Right(Set("pageTitle")), bot).edit("pageText")
      mwError(failed).code === "edit-failure"
      posted() must haveSize(1)
    }

    "name what else the wiki said, but neither a token nor a text" in {
      val (bot, _) = postingBot(refusal)
      namesTheCaptcha(
        mwError(new PageQueryImplDsl(Right(Set("pageTitle")), bot).edit("pageText"))
      )
    }
  }
}
