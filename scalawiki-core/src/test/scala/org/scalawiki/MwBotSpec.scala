package org.scalawiki

import ch.qos.logback.classic.Level
import org.scalawiki.dto.MwException
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.cmd.query.{Query, TitlesParam}
import org.scalawiki.util.{HttpStub, LogLines, MockBotSpec}
import org.specs2.mutable.Specification
import play.api.libs.json.{JsValue, Reads}
import spray.util.pimpFuture
import ua.org.wikimedia.mediawiki4s.testkit.{Reply, Step, TestSession}

import java.nio.charset.StandardCharsets
import java.nio.file.Files

class MwBotSpec extends Specification with MockBotSpec {

  // some examples read the log, which all bots share
  sequential

  private val read = Map("action" -> "query", "titles" -> "Example")

  private val page =
    """{"query":{"pages":[{"pageid":1,"ns":0,"title":"Example"}]}}"""

  private val edit = Map("action" -> "edit", "title" -> "Example", "text" -> "x")

  private val saved = """{"edit":{"result":"Success"}}"""

  private def requestLines(lines: Seq[String]): Seq[String] =
    lines.filter(line => line.contains(" GET url: ") || line.contains(" POST equivalent to: "))

  "a request" should {
    "be a POST from post, run and json, also when it is short" in {
      val stub = HttpStub(read, page)
      val run = HttpStub(read + ("continue" -> ""), page)
      val (bot, backend) = scriptedBot()(stub.step, stub.step, run.step)

      bot.post(read).await === page
      (bot.json(read).await \ "query" \ "pages" \ 0 \ "pageid").as[Long] === 1L
      bot.run(Action(Query(TitlesParam(Seq("Example"))))).await.map(_.title) === Seq("Example")

      backend.sent.map(_.method) === Vector("POST", "POST", "POST")
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "be a GET from get" in {
      val (bot, backend) = scriptedBot()(HttpStub(read, page).step)

      bot.get(read).await === page
      backend.sent.map(_.method) === Vector("GET")
    }

    "ask for the order of the pages only when it is a query" in {
      val own = read + ("indexpageids" -> "")
      val parse = Map("action" -> "parse", "page" -> "Example")
      val (bot, backend) = scriptedBot()(
        HttpStub(read, page).step,
        HttpStub(own, page).step,
        HttpStub(parse, "{}").step
      )
      bot.get(read).await
      bot.post(own).await
      bot.post(parse).await

      backend.sent.map(_.params.get("indexpageids")) === Vector(Some("1"), Some(""), None)
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "log one line, whoever asks" in {
      val stub = HttpStub(read, page)
      val run = HttpStub(read + ("continue" -> ""), page)
      val (bot, _) = scriptedBot()(stub.step, stub.step, stub.step, run.step)

      val lines = requestLines(LogLines.of(classOf[MwBotImpl]) {
        bot.get(read).await
        bot.post(read).await
        bot.json(read).await
        bot.run(Action(Query(TitlesParam(Seq("Example"))))).await
      })

      val url = s"https://$host/w/api.php?"
      lines must haveSize(4)
      lines.head must startWith(s"$host GET url: $url")
      lines.tail must contain(startWith(s"$host POST equivalent to: $url")).forall
      lines must contain(contain("titles=Example")).forall
    }

    "log no secret" in {
      val secret = Map("lgtoken" -> "cafebabe", "lgpassword" -> "swordfish", "token" -> "deadbeef")
      val params = edit ++ secret
      val (bot, _) = scriptedBot()(HttpStub(params, saved).step, HttpStub(params, saved).step)

      val lines = requestLines(LogLines.of(classOf[MwBotImpl]) {
        bot.post(params).await
        bot.get(params).await
      })

      lines must haveSize(2)
      forall(lines) { line =>
        secret.keys.foreach(name => line must contain(s"$name=<redacted>"))
        secret.values.foreach(value => line must not(contain(value)))
        line must contain("title=Example")
      }
    }
  }

  "an error of the API" should {
    val codes = Seq("nosuchaction", "readonly")

    def error(code: String) = s"""{"errors":[{"code":"$code","text":"example"}]}"""

    def failsWith(code: String)(result: => Any) =
      result must throwA[MwException].like { case e: MwException =>
        e.code === code
        e.info === "example"
        e.params("titles") === "Example"
      }

    "fail post, json, get and run with its code" in {
      forall(codes) { code =>
        // readonly is asked for again, once by this configuration
        val times = if (code == "readonly") 2 else 1
        val stubs = Seq.fill(3 * times)(HttpStub(read, error(code))) ++
          Seq.fill(times)(HttpStub(read + ("continue" -> ""), error(code)))
        val (bot, backend) = scriptedBot()(stubs.map(_.step)*)

        failsWith(code)(bot.post(read).await)
        failsWith(code)(bot.json(read).await)
        failsWith(code)(bot.get(read).await)
        failsWith(code)(bot.run(Action(Query(TitlesParam(Seq("Example"))))).await)
        backend.assertExhausted() must not(throwA[Throwable])
      }
    }

    "keep what its code means" in {
      def failure(code: String) = {
        val stub = HttpStub(edit, s"""{"error":{"code":"$code","info":"x"}}""")
        val (bot, _) = scriptedBot()(stub.step, stub.step)
        bot.post(Reads.of[JsValue], edit).failed.await.asInstanceOf[MwException]
      }
      failure("ratelimited").transient must beTrue
      failure("editconflict").conflict must beTrue
      failure("protectedpage").expected must beFalse
    }

    "be one warning without a stack trace when the wiki stays busy" in {
      val page = "<html>\n<body>too many\nrequests</body>\n</html>"
      val busy = Seq(Reply.json(error("ratelimited")), Reply.status(429, page))
      def logged(params: Map[String, String], reply: Reply)(ask: MwBot => Any) = {
        val step = HttpStub(params, "").step.copy(reply = reply)
        val (bot, _) = scriptedBot()(step, step)
        LogLines
          .events(classOf[MwBotImpl].getName)(ask(bot))
          .filter(_.getLevel.isGreaterOrEqual(Level.WARN))
      }
      forall(busy) { reply =>
        val posted = logged(edit, reply)(_.post(Reads.of[JsValue], edit).failed.await)
        val query = Action(Query(TitlesParam(Seq("Example"))))
        val run = logged(read + ("continue" -> ""), reply)(_.run(query).failed.await)
        forall(Seq(posted, run)) { events =>
          events.map(_.getLevel) === Seq(Level.WARN)
          events.head.getThrowableProxy must beNull
          events.head.getFormattedMessage must not(contain("\n"))
        }
      }
    }

    "show no secret" in {
      val params = edit + ("token" -> "cafebabe")
      val stub = HttpStub(params, error("badtoken"))
      val (bot, _) = scriptedBot()(stub.step)
      bot.post(params).failed.await.toString must not(contain("cafebabe"))
    }
  }

  "a request with a token" should {
    val params = edit + ("token" -> "cafebabe")

    "not be sent without a login" in {
      val (bot, backend) = scriptedBot(testConfig(_).copy(anonymousWrites = false))()

      bot.post(params).await must throwA[IllegalStateException]("needs a login")
      bot.post(Reads.of[JsValue], params).await must throwA[IllegalStateException]
      backend.sent must beEmpty
    }

    "be sent once when its answer is lost" in {
      val lost = Step.api(params.toSeq*)(Reply.fail(new java.net.SocketException("reset")))
      val (bot, backend) = scriptedBot()(lost, lost)

      bot.post(params).failed.await
      backend.sent must haveSize(1)
    }

    "get a new token when the bot's own is refused" in {
      val stale = bodyWith("stale")
      val fresh = bodyWith("fresh")
      val (bot, backend) = scriptedBot()(
        HttpStub.token("stale").step,
        HttpStub(stale, """{"errors":[{"code":"badtoken","text":"old"}]}""").step,
        HttpStub.token("fresh").step,
        HttpStub(fresh, saved).step
      )

      bot.post(edit + ("token" -> bot.token)).await === saved
      bot.token === "fresh"
      backend.assertExhausted() must not(throwA[Throwable])
    }

    "not promise that it writes nothing, as one without a token does" in {
      val purge = Map("action" -> "purge", "titles" -> "Example")
      val withToken = purge + ("token" -> "cafebabe")
      val answer = """{"purge":[{"ns":0,"title":"Example","purged":true}]}"""
      val (bot, backend) =
        scriptedBot()(HttpStub(purge, answer).step, HttpStub(withToken, answer).step)

      bot.post(purge).await === answer
      bot.post(withToken).await === answer
      backend.sent.map(_.headers.contains("promise-non-write-api-action")) === Vector(true, false)
    }

    def bodyWith(token: String) = edit + ("token" -> token)
  }

  "token" should {
    "be the session's csrf token, asked for once" in {
      val (bot, backend) = scriptedBot()((TestSession.login() :+ TestSession.csrf())*)
      bot.login(TestSession.BotUser, TestSession.Password).await

      bot.token === TestSession.CsrfToken
      bot.token === TestSession.CsrfToken
      backend.assertExhausted() must not(throwA[Throwable])
    }
  }

  "postFile" should {
    "send the file and the parameters as a write" in {
      val file = Files.createTempFile("mwbot-spec", ".jpg")
      Files.write(file, Array[Byte](1, 2, 3))
      val params = Map("action" -> "upload", "filename" -> "Example.jpg", "token" -> "cafebabe")
      val (bot, backend) =
        scriptedBot()(HttpStub(params, """{"upload":{"result":"Success"}}""").step)

      bot
        .postFile(json.MwReads.uploadResponseReads, params, "file", file.toString)
        .await === "Success"

      val Seq(sent) = backend.sent.head.files
      sent.name === "file"
      sent.fileName === file.getFileName.toString
      sent.size === 3
      Files.delete(file)
      backend.assertExhausted() must not(throwA[Throwable])
    }
  }

  "what is not the API" should {
    "be read with the User-Agent" in {
      val title = "User:Example/Тест_&_more"
      val (bot, backend) = scriptedBot()(
        Step.exact("title" -> title, "action" -> "raw")(Reply.json("some text")),
        Step.exact()(Reply.json("bytes"))
      )

      bot.pageText("user:Example/Тест & more").await === "some text"
      new String(
        bot.getByteArray("https://upload.example.org/Example.jpg").await,
        StandardCharsets.UTF_8
      ) === "bytes"

      val Seq(text, bytes) = backend.sent
      text.uri must startWith(s"https://$host/w/index.php?")
      bytes.uri === "https://upload.example.org/Example.jpg"
      backend.sent.map(_.method) === Vector("GET", "GET")
      backend.sent.map(_.headers("user-agent")) must contain(startWith("ScalaWiki/")).forall
    }
  }

  "get page text" should {
    "return a page text" in {
      val pageText = "some vandalism"

      val bot = getBot(
        HttpStub(
          Map("title" -> "PageTitle", "action" -> "raw"),
          pageText,
          "/w/index.php"
        )
      )

      bot.pageText("pageTitle").await === pageText
    }
  }

  "get missing page text" should {
    "return error" in {

      val bot = getBot(
        HttpStub(
          Map("title" -> "PageTitle", "action" -> "raw"),
          null,
          "/w/index.php"
        )
      )

      bot.pageText("pageTitle").await === "" // TODO error
    }
  }

  "generator to version" should {
    import MediaWikiVersion._
    "parse out prefix" in {
      fromGenerator("MediaWiki 1.26.2") === MediaWikiVersion("1.26")
    }

    "parse out suffix" in {
      fromGenerator("MediaWiki 1.27.0-wmf.19") === MediaWikiVersion("1.27")
    }

    "parse out Debian suffix" in {
      fromGenerator("MediaWiki 1.19.20+dfsg-0+deb7u3") === MediaWikiVersion(
        "1.19"
      )
    }

    "parse custom to unknow" in {
      fromGenerator("MediaWiki") === MediaWikiVersion.UNKNOWN
    }
  }

  "MediaWikiVersion" should {
    "be ordered" in {
      MediaWikiVersion("1.24") must beLessThan(MediaWikiVersion("1.25"))
      MediaWikiVersion("1.19") must beLessThan(MediaWikiVersion("1.24"))
    }
  }
}
