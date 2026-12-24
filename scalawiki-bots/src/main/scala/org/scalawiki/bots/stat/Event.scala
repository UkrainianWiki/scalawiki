package org.scalawiki.bots.stat

import java.time.ZonedDateTime

import com.typesafe.config.{Config, ConfigFactory}
import org.scalawiki.util.ConfigReads.zonedDateTime

import scala.util.Try

case class ArticlesEvent(
    name: String,
    start: ZonedDateTime,
    end: ZonedDateTime,
    newTemplate: String,
    improvedTemplate: String,
    id: Option[String] = None
)

object Events {

  import scala.jdk.CollectionConverters._

  def fromConfig(c: Config) =
    new ArticlesEvent(
      c.getString("name"),
      zonedDateTime(c, "start"),
      zonedDateTime(c, "end"),
      c.getString("new-template"),
      c.getString("improved-template"),
      Try(c.getString("id")).toOption
    )

  def events() = {
    val conf = ConfigFactory.load("articles-events.conf")
    val contests = conf.getConfigList("contests").asScala.map(fromConfig)
    val weeks = conf.getConfigList("weeks").asScala.map(fromConfig)
    (contests, weeks)
  }

  def main(args: Array[String]): Unit = {
    val (contests, weeks) = events()

    println(s"Contests: ${contests.mkString("\n")}")
    println(s"Weeks: ${weeks.mkString("\n")}")
  }
}
