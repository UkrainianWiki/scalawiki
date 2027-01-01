package org.scalawiki

import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.{MwException, Page, Site}
import org.scalawiki.http.HttpClientSttp
import org.scalawiki.json.MwReads._
import org.scalawiki.query.{DslQuery, PageQuery, SinglePageQuery}
import org.scalawiki.transport._
import org.scalawiki.util.{AsyncGate, DryRun, FutureCache}
import org.slf4j.{Logger, LoggerFactory}
import play.api.libs.json._
import sttp.client4.Backend
import sttp.model.Uri
import ua.org.wikimedia.mediawiki4s.api.{ApiCall, ApiRequest, FilePart, ParamValue}
import ua.org.wikimedia.mediawiki4s.session.Credentials
import ua.org.wikimedia.mediawiki4s.{LoginFailed, Wiki, WikiConfig}

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._
import scala.concurrent.{Await, Future, blocking}
import scala.util.{Failure, Success}

trait ActionBot {

  def run(
      action: Action,
      context: Map[String, String] = Map.empty,
      limit: Option[Long] = None
  ): Future[Iterable[Page]]

  def log: Logger

}

trait MwBot extends ActionBot {

  def host: String

  def login(user: String, password: String): Future[String]

  def run(
      action: Action,
      context: Map[String, String] = Map.empty,
      limit: Option[Long] = None
  ): Future[Iterable[Page]]

  def get(params: Map[String, String]): Future[String]

  def post(params: Map[String, String]): Future[String]

  /** The answer to a POST of `params` as JSON; an [[MwBotImpl]] gives it without making text of it
    * first. `DslQuery` calls it only of an [[MwBotImpl]], and `post` of any other bot.
    */
  def json(params: Map[String, String]): Future[JsValue] = post(params).map(Json.parse)

  def getByteArray(url: String): Future[Array[Byte]]

  def post[T](reads: Reads[T], params: (String, String)*): Future[T]

  def post[T](reads: Reads[T], params: Map[String, String]): Future[T]

  def postMultiPart[T](reads: Reads[T], params: Map[String, String]): Future[T]

  def postFile[T](
      reads: Reads[T],
      params: Map[String, String],
      fileParam: String,
      filename: String
  ): Future[T]

  def page(title: String): SinglePageQuery

  def page(id: Long): SinglePageQuery

  def pageText(title: String): Future[String]

  def token: String

  /** Drop any cached CSRF/edit token so the next [[token]] read fetches a fresh
    * one. Call this when the wiki rejects an edit with `badtoken` (the token
    * expired mid-run). No-op for bots that do not cache a token, and for
    * [[MwBotImpl]], whose session replaces a refused token by itself. */
  def invalidateToken(): Unit = ()

  def await[T](future: Future[T]): T

  def mediaWikiVersion: MediaWikiVersion
}

case class MediaWikiVersion(version: String) extends Ordered[MediaWikiVersion] {
  override def compare(that: MediaWikiVersion): Int =
    version.compareTo(that.version)
}

object MediaWikiVersion {

  val UNKNOWN: MediaWikiVersion = MediaWikiVersion("(UNKNOWN)")

  val MW_1_24: MediaWikiVersion = MediaWikiVersion("1.24")

  def fromGenerator(generator: String): MediaWikiVersion = {
    "MediaWiki (\\d+\\.\\d+)".r
      .findFirstMatchIn(generator)
      .map(_.group(1))
      .fold(UNKNOWN)(MediaWikiVersion.apply)
  }
}

/** A bot of one wiki. mediawiki4s sends its requests: it logs in, keeps the cookies and the
  * tokens, retries, and reads the errors of the answers.
  *
  *   - Answers have the format `formatversion=2`.
  *   - An error of the API fails the `Future` with an [[MwException]] of its code.
  *   - A request with a `token` parameter is a write: without a login it fails and is not sent, and
  *     in a dry run ([[DryRun]]) it is not sent either.
  *
  * @param backend
  *   sends the requests; by default one that all bots share
  * @param configure
  *   changes the configuration that `WikiConfigs.forSite` gives for the site
  */
class MwBotImpl(
    val site: Site,
    backend: Backend[Future] = MwBot.backend,
    configure: WikiConfig => WikiConfig = identity
) extends MwBot {

  def this(host: String) = this(Site.host(host))

  def this(host: String, backend: Backend[Future]) = this(Site.host(host), backend)

  def this(host: String, backend: Backend[Future], configure: WikiConfig => WikiConfig) =
    this(Site.host(host), backend, configure)

  private val CsrfToken = "csrf"

  private val limited = HostLimit(backend)

  private[scalawiki] val wiki: Wiki[Future] =
    Wiki(configure(WikiConfigs.forSite(site)), limited)

  private val pages = new HttpClientSttp(limited, wiki.config.userAgent.value)

  /** One login at a time, so that a refused one does not end the session of the next. */
  private val logins = new AsyncGate(1)

  /** The last token that [[token]] gave. */
  @volatile private var givenToken: Option[String] = None

  override def host: String = site.domain

  val baseUrl: String =
    site.protocol + "://" + host + site.portStr + site.scriptPath

  val indexUrl: String = baseUrl + "/index.php"

  val apiUrl: String = baseUrl + "/api.php"

  def encodeTitle(title: String): String = MwUtils.normalize(title)

  override def log: Logger = LoggerFactory.getLogger(classOf[MwBotImpl])

  override def login(user: String, password: String): Future[String] = {
    require(user != null, "User is null")
    require(password != null, "Password is null")

    log.info(s"$host login user: $user")

    logins.submit {
      wiki.session.login(Credentials.BotPassword(user, password)).transformWith {
        case Success(_)     => Future.successful("Success")
        case Failure(error) => readAnonymously().flatMap(_ => notLoggedIn(user, error))
      }
    }
  }

  /** Forgets the credentials that a failed login leaves in the session: with them every later
    * request would assert a login that there is not, and the wiki would refuse it. Nothing is sent,
    * since no one is logged in.
    */
  private def readAnonymously(): Future[Unit] = wiki.session.logout.recover { case _ => () }

  /** The answer to a request of the session. When the wiki had ended the session and refuses the
    * login that mediawiki4s then makes by itself, the request fails with that refusal, and the bot
    * goes on as after a refused [[login]]: it reads anonymously and sends no write, until the
    * program calls [[login]]. A login that failed otherwise (no connection, HTTP 5xx) is made again
    * for the next request.
    */
  private def inSession[T](answer: Future[T]): Future[T] = answer.recoverWith {
    case refusal: LoginFailed => dropLogin(refusal).flatMap(_ => Future.failed(refusal))
  }

  /** Forgets the credentials that the wiki refused, unless someone is logged in by now: the program
    * may have called [[login]] since. The session tells a user it has without a request; without
    * one it asks the wiki, which refuses the assertion of a login that there is not.
    */
  private def dropLogin(refusal: LoginFailed): Future[Unit] = logins.submit {
    wiki.session.userInfo.transformWith {
      case Success(_) => Future.unit
      case Failure(_) =>
        log.warn(
          s"$host no longer logged in: ${described(refusal)}; " +
            "reading anonymously until the next call of login"
        )
        readAnonymously()
    }
  }

  private def described(refusal: LoginFailed): String =
    refusal.result + refusal.reason.fold("")(r => s" ($r)")

  private def notLoggedIn(user: String, error: Throwable): Future[String] = error match {
    case refusal: LoginFailed =>
      log.warn(s"$host login of $user failed: ${described(refusal)}")
      Future.successful(refusal.result)
    case other =>
      Future.failed(
        WikiErrors.toMwException(other, Map("action" -> "login", "lgname" -> user))
      )
  }

  /** The csrf token of the session, asked for once. */
  override def token: String = {
    val params = Map("action" -> "query", "meta" -> "tokens")
    val csrf = await(
      inSession(wiki.session.token(CsrfToken))
        .transform(identity, WikiErrors.toMwException(_, params))
    )
    givenToken = Some(csrf)
    csrf
  }

  override lazy val mediaWikiVersion: MediaWikiVersion = await(
    getMediaWikiVersion
  )

  def getMediaWikiVersion: Future[MediaWikiVersion] =
    get(
      siteInfoReads,
      "action" -> "query",
      "meta" -> "siteinfo"
    ) map MediaWikiVersion.fromGenerator

  override def run(
      action: Action,
      context: Map[String, String] = Map.empty,
      limit: Option[Long] = None
  ): Future[Iterable[Page]] = {
    new DslQuery(action, this, context)
      .run(limit = limit)
      .map(_.allPages)
      .recover {
        // DslQuery has logged it, in one line
        case e: MwException if e.expected => throw e
        case t: Throwable =>
          log.error(s"Error ${t.getMessage} running action" + action, t)
          throw t
      }
  }

  def get[T](reads: Reads[T], params: (String, String)*): Future[T] =
    typed(reads, send(params.toMap, post = false))

  override def getByteArray(url: String): Future[Array[Byte]] = pages.getBytes(url)

  override def post[T](reads: Reads[T], params: (String, String)*): Future[T] =
    post(reads, params.toMap)

  override def post[T](
      reads: Reads[T],
      params: Map[String, String]
  ): Future[T] =
    typed(reads, send(params, post = true))

  override def postMultiPart[T](
      reads: Reads[T],
      params: Map[String, String]
  ): Future[T] =
    post(reads, params)

  override def postFile[T](
      reads: Reads[T],
      params: Map[String, String],
      fileParam: String,
      filename: String
  ): Future[T] = {
    def file: FilePart = {
      val path = Paths.get(filename)
      FilePart(fileParam, path.getFileName.toString, "image/jpeg", Files.readAllBytes(path))
    }
    typed(reads, send(params, post = true, () => Vector(file)))
  }

  /** What `reads` takes from the answer. */
  private def typed[T](reads: Reads[T], answer: Future[JsValue]): Future[T] = {
    val read = answer.map { json =>
      json.validate(using reads).getOrElse(throw MwException("", Json.stringify(json)))
    }
    logFailure(read)
  }

  /** The answer, which completes when its failure is in the log. */
  private def logFailure[T](answer: Future[T]): Future[T] =
    answer.andThen {
      // Without a stack trace: a conflict is recovered by whoever asked, and the others say that
      // the wiki stayed busy, or refused the new token too, until the attempts ended.
      case Failure(e: MwException) if e.conflict  => log.info(s"mediawiki ${e.line}")
      case Failure(e: MwException) if e.transient => log.warn(s"mediawiki ${e.line}")
      case Failure(e)                             => log.error("mediawiki error", e)
    }

  /** Sends a write of mediawiki4s and gives what `read` makes of its result, or the error of the
    * wiki as an [[MwException]]. Nothing here repeats it. The caller asks [[DryRun]] first.
    *
    * @param shown
    *   the parameters that the exception names
    */
  private[scalawiki] def write[R, T](call: ApiCall[R], shown: Map[String, String])(
      read: R => T
  ): Future[T] =
    logFailure(inSession(wiki.call(call)).transform(read, WikiErrors.toMwException(_, shown)))

  def pagesByTitle(titles: Set[String]): PageQuery =
    PageQuery.byTitles(titles, this)

  def pagesById(ids: Set[Long]): PageQuery = PageQuery.byIds(ids, this)

  override def page(title: String): SinglePageQuery =
    PageQuery.byTitle(title, this)

  override def page(id: Long): SinglePageQuery = PageQuery.byId(id, this)

  override def pageText(title: String): Future[String] = {
    val params = Map("title" -> encodeTitle(title), "action" -> "raw")
    pages.get(Uri.unsafeParse(indexUrl).addParams(params).toString)
  }

  override def get(params: Map[String, String]): Future[String] = {
    logRequest("GET url", params)
    send(params, post = false).map(Json.stringify)
  }

  override def post(params: Map[String, String]): Future[String] =
    json(params).map(Json.stringify)

  override def json(params: Map[String, String]): Future[JsValue] = {
    logRequest("POST equivalent to", params)
    send(params, post = true)
  }

  /** Logs the request as an address, unless a dry run does not send it;
    * `scripts/compare/summarize.py` counts these lines.
    */
  private def logRequest(kind: String, params: Map[String, String]): Unit =
    if (!isHeldBack(params)) {
      val query = params.map {
        case (name, _) if Secrets.isSecret(name) => s"$name=${Secrets.Redacted}"
        case (name, value) => s"$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
      }
      log.info(s"$host $kind: ${query.mkString(apiUrl + "?", "&", "")}")
    }

  /** Sends a request and gives its answer, or the error of the wiki as an [[MwException]].
    *
    * @param files
    *   read when the request is sent, so not in a dry run
    */
  private def send(
      params: Map[String, String],
      post: Boolean,
      files: () => Vector[FilePart] = () => Vector.empty
  ): Future[JsValue] =
    if (isHeldBack(params))
      Future.successful(MwBot.notSent(params.getOrElse("action", ""), this))
    else
      Future(blocking(files()))
        .flatMap { parts =>
          inSession(wiki.request(request(params, post).copy(files = parts)))
        }
        .transform(
          answer => UjsonToPlay(answer.body),
          error => WikiErrors.toMwException(error, params)
        )

  private def isWrite(params: Map[String, String]): Boolean = params.contains("token")

  private def isHeldBack(params: Map[String, String]): Boolean =
    isWrite(params) && DryRun.isEnabled

  private def request(params: Map[String, String], post: Boolean): ApiRequest = {
    // The session's own token is left to the session, which gets a new one when it is refused.
    val sessionToken = params.get("token").exists(givenToken.contains)
    val sent = params -- Seq("action") -- (if (sessionToken) Seq("token") else Nil)
    val action = params.getOrElse("action", "")
    // Without the ids the parser cannot tell the order in which the query found its pages.
    val all = if (action == "query") Map("indexpageids" -> "1") ++ sent else sent
    ApiRequest(
      action,
      all.toVector.map { case (name, value) => name -> ParamValue.Single(value) },
      post = post,
      write = isWrite(params),
      token = if (sessionToken) Some(CsrfToken) else None
    )
  }

  override def await[T](future: Future[T]): T = Await.result(future, MwBot.AwaitTimeout)
}

object MwBot {

  private[scalawiki] val AwaitTimeout = 15.minutes

  /** What sends the requests of every bot that is not given a backend of its own. */
  lazy val backend: Backend[Future] = JavaBackend()

  /** Counts and logs a write that a dry run does not send, and gives the answer to it. */
  private[scalawiki] def notSent(action: String, bot: MwBot): JsValue = {
    DryRun.skipWrite()
    bot.log.info(s"Dry run: not sending action=$action to ${bot.host}")
    Json.obj("dryrun" -> Json.obj("action" -> action))
  }

  def create(
      site: Site,
      loginInfo: Option[LoginInfo],
      backend: Backend[Future] = MwBot.backend
  ): MwBot = {
    val bot = new MwBotImpl(site, backend)

    // A failed login must stop the caller: carrying on anonymously only fails
    // every edit later (assertbotfailed), and each new bot retries the login.
    loginInfo.foreach { info =>
      val result = bot.await(bot.login(info.login, info.password))
      if (result != "Success")
        throw MwException(
          s"login-$result",
          s"${site.domain}: login of ${info.login} failed: $result"
        )
    }
    bot
  }

  val cache: FutureCache[String, MwBot] = new FutureCache

  def fromHost(
      host: String,
      protocol: String = "https",
      port: Option[Int] = None,
      loginInfo: Option[LoginInfo] = LoginInfo.fromEnv(),
      backend: Backend[Future] = MwBot.backend
  ): MwBot = {
    fromSite(Site.host(host, protocol, port), loginInfo, backend)
  }

  def fromSite(
      site: Site,
      loginInfo: Option[LoginInfo] = LoginInfo.fromEnv(),
      backend: Backend[Future] = MwBot.backend
  ): MwBot = {
    Await.result(
      cache(
        site.domain,
        { () =>
          Future {
            create(site, loginInfo, backend)
          }
        }
      ),
      1.minute
    )
  }

  val commons: String = Site.commons.domain

  val ukWiki: String = Site.ukWiki.domain

}
