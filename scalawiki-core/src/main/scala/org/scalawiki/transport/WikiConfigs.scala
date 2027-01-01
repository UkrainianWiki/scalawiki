package org.scalawiki.transport

import org.scalawiki.dto.Site
import sttp.model.Uri
import ua.org.wikimedia.mediawiki4s.{UserAgent, WikiConfig}

import scala.concurrent.duration._

/** The mediawiki4s configuration of a scalawiki [[Site]]. */
private[scalawiki] object WikiConfigs {

  private val UserAgentVariables = Seq("SCALAWIKI_USER_AGENT", "MEDIAWIKI4S_USER_AGENT")

  private val WriteIntervalVariable = "SCALAWIKI_WRITE_INTERVAL"

  private val DefaultUserAgent = "ScalaWiki/0.8 (https://github.com/UkrainianWiki/scalawiki)"

  /** The most requests in flight at once at one host. */
  val MaxConcurrent = 2

  /** How long each attempt waits for an answer: a query over a large category can take minutes. */
  private val ReadTimeout = 5.minutes

  /** The User-Agent of each request, as [[forSite]] says. */
  def userAgent(env: Map[String, String] = sys.env): String =
    UserAgentVariables.flatMap(variable(env, _)).headOption.getOrElse(DefaultUserAgent)

  /** The configuration of the site's wiki. From `env`:
    *
    *   - the user agent: `SCALAWIKI_USER_AGENT`, else `MEDIAWIKI4S_USER_AGENT`, else scalawiki's
    *     project page;
    *   - the pause between writes: `SCALAWIKI_WRITE_INTERVAL` whole seconds, none by default.
    *
    * An empty variable counts as unset.
    *
    * @throws IllegalArgumentException
    *   when the write interval is not a number of seconds, zero or more
    */
  def forSite(site: Site, env: Map[String, String] = sys.env): WikiConfig =
    WikiConfig(
      endpoint = Uri.unsafeParse(s"${site.protocol}://${site.domain}${site.portStr}${site.scriptPath}/api.php"),
      userAgent = UserAgent(userAgent(env)),
      maxConcurrent = MaxConcurrent,
      writeInterval =
        variable(env, WriteIntervalVariable).fold[FiniteDuration](Duration.Zero)(writeInterval),
      readTimeout = ReadTimeout
    )

  private def variable(env: Map[String, String], name: String): Option[String] =
    env.get(name).filter(_.trim.nonEmpty)

  private def writeInterval(value: String): FiniteDuration =
    value.trim.toIntOption
      .filter(_ >= 0)
      .getOrElse(
        throw new IllegalArgumentException(s"$WriteIntervalVariable must be a number of seconds, zero or more: $value")
      )
      .seconds
}
