package org.scalawiki.transport

import org.scalawiki.dto.Site
import org.specs2.mutable.Specification
import ua.org.wikimedia.mediawiki4s.AssertAs

import scala.concurrent.duration._

class WikiConfigsSpec extends Specification {

  private def config(env: (String, String)*) = WikiConfigs.forSite(Site.commons, env.toMap)

  "WikiConfigs" should {

    "endpoint" in {
      WikiConfigs.forSite(Site.commons, Map.empty).endpoint.toString === "https://commons.wikimedia.org/w/api.php"
      WikiConfigs.forSite(Site.host("localhost", "http", Some(8080)), Map.empty).endpoint.toString ===
        "http://localhost:8080/w/api.php"
    }

    "waits" in {
      config().readTimeout === 5.minutes
    }

    "concurrency, assertion and interval" in {
      val c = config()
      c.maxConcurrent === 2
      c.assertAs === AssertAs.User
      c.anonymousWrites === false
      c.writeInterval === 0.seconds
      config("SCALAWIKI_WRITE_INTERVAL" -> "2").writeInterval === 2.seconds
      config("SCALAWIKI_WRITE_INTERVAL" -> "x").must(throwA[IllegalArgumentException])
      config("SCALAWIKI_WRITE_INTERVAL" -> "-1").must(throwA[IllegalArgumentException])
    }

    "user agent" in {
      def ua(env: (String, String)*) = config(env*).userAgent.value
      ua("SCALAWIKI_USER_AGENT" -> "A/1", "MEDIAWIKI4S_USER_AGENT" -> "B/1") === "A/1"
      ua("MEDIAWIKI4S_USER_AGENT" -> "B/1") === "B/1"
      ua("SCALAWIKI_USER_AGENT" -> "", "MEDIAWIKI4S_USER_AGENT" -> "B/1") === "B/1"
      ua("SCALAWIKI_USER_AGENT" -> "", "MEDIAWIKI4S_USER_AGENT" -> "") ===
        "ScalaWiki/0.8 (https://github.com/UkrainianWiki/scalawiki)"
      ua() === "ScalaWiki/0.8 (https://github.com/UkrainianWiki/scalawiki)"
    }
  }
}
