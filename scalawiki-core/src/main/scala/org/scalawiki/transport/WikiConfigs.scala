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

  private val MaxConcurrent = 2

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
  def forSite(site: Site, env: Map[String, String] = sys.env): WikiConfig = {
    def variable(name: String): Option[String] = env.get(name).filter(_.trim.nonEmpty)

    WikiConfig(
      endpoint = Uri.unsafeParse(s"${site.protocol}://${site.domain}${site.portStr}${site.scriptPath}/api.php"),
      userAgent = UserAgent(UserAgentVariables.flatMap(variable).headOption.getOrElse(DefaultUserAgent)),
      maxConcurrent = MaxConcurrent,
      writeInterval = variable(WriteIntervalVariable).fold[FiniteDuration](Duration.Zero)(writeInterval)
    )
  }

  private def writeInterval(value: String): FiniteDuration =
    value.trim.toIntOption
      .filter(_ >= 0)
      .getOrElse(
        throw new IllegalArgumentException(s"$WriteIntervalVariable must be a number of seconds, zero or more: $value")
      )
      .seconds
}
