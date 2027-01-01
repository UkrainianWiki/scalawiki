package org.scalawiki.util

import org.scalawiki.MwBot
import org.scalawiki.dto.Site

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

object SharedBots {

  /** Runs `test` with `bot` as the shared bot of its site, and puts back what was there. */
  def using[T](site: Site, bot: MwBot)(test: => T): T = {
    val previous = MwBot.cache.get(site.domain)
    MwBot.cache.remove(site.domain)
    MwBot.cache.put(site.domain, Future.successful(bot))
    try test
    finally {
      MwBot.cache.remove(site.domain)
      previous.foreach(MwBot.cache.put(site.domain, _))
    }
  }
}
