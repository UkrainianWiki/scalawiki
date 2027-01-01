package org.scalawiki.container

import com.github.dockerjava.api.command.CreateContainerCmd
import com.github.dockerjava.api.model.{ExposedPort, PortBinding, Ports}
import org.scalawiki.dto.Site
import org.scalawiki.{LoginInfo, MwBot, MwBotImpl}
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.{ExecConfig, GenericContainer}
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.{DockerImageName, MountableFile}
import play.api.libs.json.{JsObject, JsValue, Json}
import sttp.client4.Backend

import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.{InetAddress, URI, URLEncoder}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration
import scala.concurrent.Future
import scala.util.{Failure, Try}

/** An account of the throw-away wiki. Its password is shown nowhere. */
final class Account(val login: String, val password: String) extends LoginInfo {
  def name: String = login.takeWhile(_ != '@')
  override def toString: String = s"Account($name)"
}

/** A revision as the wiki itself tells it. */
case class SavedRevision(id: Long, user: String, comment: String, text: String)

case class SavedMail(to: String, from: String, subject: String, body: String)

case class SavedFile(size: Int, mime: String, comment: String, sha1: String)

/** A throw-away MediaWiki in a container, one for all the specs of a test JVM: started when a spec
  * first asks for it, and removed when the JVM ends (by Testcontainers' helper if it is killed).
  *
  * It answers on a free port of the loopback interface only. Its state is read here by plain
  * requests, not by the bot that the specs are about.
  */
final class WikiContainer private () {
  import WikiContainer._

  private val container = new MediaWiki
  for (file <- Seq("setup.sh", "account.sh", "settings.php"))
    container.withCopyFileToContainer(
      MountableFile.forClasspathResource(s"container/$file"),
      s"/container/$file"
    )
  container
    .withExposedPorts(WebPort)
    .withCreateContainerCmdModifier((create: CreateContainerCmd) => {
      val loopback = new PortBinding(Ports.Binding.bindIp("127.0.0.1"), new ExposedPort(WebPort))
      create.getHostConfig.withPortBindings(loopback)
      ()
    })
    .withCommand("bash", "/container/setup.sh", SiteName)
    .waitingFor(
      Wait
        .forHttp("/w/api.php?action=query&meta=siteinfo&format=json")
        .forResponsePredicate(_.contains(SiteName))
        .withStartupTimeout(Duration.ofMinutes(3))
    )
  sys.addShutdownHook(container.stop())
  container.start()

  requireLoopback(container.getHost)

  val port: Int = container.getMappedPort(WebPort)

  private val http = HttpClient.newHttpClient()

  /** With the group `bot`, and an address. */
  val botAccount: Account = newAccount("ExampleBot", "bot", "bot@example.org")

  /** Without the bot right, and without an address. */
  val userAccount: Account = newAccount("ExampleUser")

  val adminAccount: Account = newAccount("ExampleAdmin", "sysop,bot")

  /** Makes an account.
    *
    * @param group
    *   its groups, divided by commas
    */
  def newAccount(name: String, group: String = "", email: String = ""): Account = {
    val made = exec("bash", "/container/account.sh", name, group, email)
    if (made.getExitCode != 0) sys.error(s"no account $name: ${made.getStderr}")
    read(s"/var/www/data/accounts/$name").linesIterator.toSeq match {
      case Seq(login, password) => new Account(login, password)
      case other                => sys.error(s"${other.size} lines for the account $name")
    }
  }

  /** As the web server's user, whose the database is. */
  private def exec(command: String*) = container.execInContainer(
    ExecConfig.builder().user("www-data").command(command.toArray).build()
  )

  private def read(path: String): String =
    container.copyFileFromContainer(path, in => new String(in.readAllBytes, UTF_8))

  /** A bot that is not logged in. */
  def anonymous(port: Int = port, backend: Backend[Future] = MwBot.backend): MwBotImpl =
    new MwBotImpl(localSite(port), backend)

  /** A bot that is logged in.
    *
    * @param port
    *   of the wiki, or of a proxy before it
    */
  def bot(
      account: Account,
      port: Int = port,
      backend: Backend[Future] = MwBot.backend
  ): MwBotImpl = {
    val bot = anonymous(port, backend)
    val result = bot.await(bot.login(account.login, account.password))
    if (result != "Success") sys.error(s"login of ${account.name}: $result")
    bot
  }

  lazy val exampleBot: MwBotImpl = bot(botAccount)

  /** Another person, for the edits that come between a bot's. */
  lazy val admin: MwBotImpl = bot(adminAccount)

  /** The answer of the wiki to a query, asked for anonymously and past scalawiki. */
  def query(params: (String, String)*): JsValue = {
    val all = params ++ Seq("action" -> "query", "format" -> "json", "formatversion" -> "2")
    val address = all.map { case (k, v) => s"$k=${URLEncoder.encode(v, UTF_8)}" }.mkString("&")
    val request = HttpRequest.newBuilder(URI.create(s"http://$Host:$port/w/api.php?$address"))
    val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(UTF_8))
    val json = Json.parse(response.body)
    if ((json \ "error").isDefined) sys.error(s"query: ${json \ "error" \ "info"}")
    json
  }

  /** The revisions of a page, the newest first; none when there is no such page. */
  def revisions(title: String): Seq[SavedRevision] = {
    val answer = query(
      "prop" -> "revisions",
      "titles" -> title,
      "rvprop" -> "ids|user|comment|content",
      "rvslots" -> "main",
      "rvlimit" -> "50"
    )
    (answer \ "query" \ "pages" \ 0 \ "revisions").asOpt[Seq[JsObject]].getOrElse(Nil).map { r =>
      SavedRevision(
        (r \ "revid").as[Long],
        (r \ "user").as[String],
        (r \ "comment").as[String],
        (r \ "slots" \ "main" \ "content").as[String]
      )
    }
  }

  /** Whether the wiki's clock, which counts whole seconds, has gone on since the page's last edit.
    * An edit over a stale revision is no conflict to MediaWiki when the edits it would undo are of
    * the same second as that revision.
    */
  def isPastSecondOf(title: String): Boolean = {
    val answer = query(
      "prop" -> "revisions",
      "titles" -> title,
      "rvprop" -> "timestamp",
      "curtimestamp" -> "1"
    )
    val edited = answer \ "query" \ "pages" \ 0 \ "revisions" \ 0 \ "timestamp"
    (answer \ "curtimestamp").as[String] > edited.as[String]
  }

  def texts(title: String): Seq[String] = revisions(title).map(_.text)

  /** The titles of a page's sections, in order. */
  def sections(title: String): Seq[String] =
    texts(title).headOption.toSeq.flatMap { text =>
      "(?m)^== *(.*?) *== *$".r.findAllMatchIn(text).map(_.group(1))
    }

  /** Whether each change of the page is marked as a bot's, the newest first. */
  def botFlags(title: String): Seq[Boolean] = {
    val answer =
      query("list" -> "recentchanges", "rctitle" -> title, "rcprop" -> "flags", "rclimit" -> "50")
    (answer \ "query" \ "recentchanges" \\ "bot").map(_.as[Boolean]).toSeq
  }

  /** The versions of a file, the newest first. */
  def files(name: String): Seq[SavedFile] = {
    val answer = query(
      "prop" -> "imageinfo",
      "titles" -> s"File:$name",
      "iiprop" -> "size|mime|comment|sha1",
      "iilimit" -> "50"
    )
    (answer \ "query" \ "pages" \ 0 \ "imageinfo").asOpt[Seq[JsObject]].getOrElse(Nil).map { f =>
      SavedFile(
        (f \ "size").as[Int],
        (f \ "mime").as[String],
        (f \ "comment").as[String],
        (f \ "sha1").as[String]
      )
    }
  }

  /** The mails that the wiki handed over to this address, the oldest first. */
  def mails(to: String): Seq[SavedMail] =
    read("/var/www/data/mails").linesIterator
      .map(Json.parse)
      .map { mail =>
        def field(name: String) = (mail \ name).as[String]
        SavedMail(field("to"), field("from"), field("subject"), field("body"))
      }
      .filter(_.to == to)
      .toSeq
}

object WikiContainer {

  /** MediaWiki 1.47.2: the multi-platform index behind `mediawiki:1.47` on 2027-01-01. */
  val Image =
    "mediawiki@sha256:6d864b91c32430983e5fd0f3167f35615f437fb7ccef8a525bc22ef566256de0"

  private val SiteName = "ScalawikiContainer"

  private val WebPort = 80

  private class MediaWiki extends GenericContainer[MediaWiki](DockerImageName.parse(Image))

  /** Set by `sbt -Dscalawiki.container=true`. */
  def isEnabled: Boolean = sys.props.get("scalawiki.container").contains("true")

  /** Tried once: when it does not start, every example that asks for it says why. */
  private lazy val started: Try[WikiContainer] =
    Try {
      if (!isEnabled) sys.error("the container specs need -Dscalawiki.container=true")
      requireNoOtherHosts()
      if (!DockerClientFactory.instance.isDockerAvailable)
        sys.error("-Dscalawiki.container=true needs Docker, and no Docker answers here")
      new WikiContainer
    }.recoverWith { case e =>
      Failure(new IllegalStateException(s"no MediaWiki container: ${e.getMessage}", e))
    }

  def apply(): WikiContainer = started.get

  /** The only host that a container spec logs in at. */
  val Host = "localhost"

  /** The wiki on this port of this machine, as bots see it. */
  def localSite(port: Int): Site = {
    requireLoopback(Host)
    Site.host(Host, "http", Some(port))
  }

  /** Fails unless this JVM knows no host but this machine, as `build.sbt` starts it. With the
    * switch alone, in an IDE say, a bot with a built-in address would reach the real wiki.
    *
    * The property is looked at first, so that no name is looked up without it. The name is tried
    * too, because Java reads the property only once: one that is set later does nothing.
    */
  def requireNoOtherHosts(): Unit = {
    val guarded = sys.props.contains(HostsFile) && Try(InetAddress.getByName(RealWiki)).isFailure
    if (!guarded)
      sys.error(
        "the container specs run only in a JVM that cannot find the real wikis: start it with " +
          s"-D$HostsFile={path of scalawiki-core/src/test/resources/container/hosts}"
      )
  }

  private val HostsFile = "jdk.net.hosts.file"

  private val RealWiki = "commons.wikimedia.org"

  /** What keeps a container spec off every other wiki, with [[requireNoOtherHosts]]. */
  private def requireLoopback(host: String): Unit =
    if (!InetAddress.getAllByName(host).forall(_.isLoopbackAddress))
      sys.error(s"the container specs log in and write on this machine only, not on $host")
}
