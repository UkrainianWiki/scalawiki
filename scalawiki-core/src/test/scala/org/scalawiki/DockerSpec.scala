package org.scalawiki

import org.scalawiki.dto.Site
import org.specs2.mutable.Specification
import org.specs2.specification.BeforeAfterSpec
import org.specs2.specification.core.Fragments

import scala.language.postfixOps
import scala.sys.process._
import scala.util.Properties

trait WithDocker extends BeforeAfterSpec {

  val win = Properties.isWin

  val dockerTestEnabled = false

  val install = "docker exec scalawiki_mediawiki_1 " +
    "php maintenance/install.php SomeWiki admin --pass 123 " +
    "--dbserver database --dbuser wikiuser --dbpass example --installdbpass root_pass --installdbuser root " +
    "--server http://localhost:8080 --scriptpath="

  def checkMysql() = {
    Seq(
      "docker",
      "exec",
      "scalawiki_database_1",
      "mysql",
      "--user=root",
      "--password=root_pass",
      "-s",
      "-e",
      "use my_wiki"
    ) ! ProcessLogger(_ => (), _ => ())
  }

  override def beforeSpec: Fragments = Fragments(fragmentFactory.step(beforeAll()))

  override def afterSpec: Fragments = Fragments(fragmentFactory.step(afterAll()))

  def beforeAll(): Unit = {
    if (dockerTestEnabled) {
      s"docker-compose rm -fsv" !

      s"docker-compose up -d" !

      println(s"waiting for mysql to be alive")
      while (checkMysql() != 0) {
        Thread.sleep(1000)
      }

      install !
    }
  }

  def afterAll(): Unit = {
    if (dockerTestEnabled) {
      s"docker-compose down" !
    }
  }
}

class DockerSpec extends Specification with WithDocker {
  "docker" should {
    "check mediawiki version" in {
      if (dockerTestEnabled) {
        val bot = MwBot.create(Site.localhost.copy(scriptPath = ""), None)
        bot.mediaWikiVersion.version.toDouble must beGreaterThanOrEqualTo(1.31)
      } else {
        ok("skip")
      }
    }
  }
}
