package org.scalawiki.util

import java.time.{LocalDate, ZonedDateTime}

import com.typesafe.config.Config

import scala.jdk.CollectionConverters._

/** Typed reads from Typesafe Config.
  *
  * Each `opt…` is `None` when the path is missing or `null`, and throws
  * `ConfigException.WrongType` on a value of the wrong type.
  */
object ConfigReads {

  def optString(c: Config, path: String): Option[String] =
    optional(c, path)(c.getString(path))

  def optStrings(c: Config, path: String): Option[Seq[String]] =
    optional(c, path)(c.getStringList(path).asScala.toList)

  def optInts(c: Config, path: String): Option[Seq[Int]] =
    optional(c, path)(c.getIntList(path).asScala.toList.map(_.intValue))

  /** An ISO-8601 date and time; anything else throws `DateTimeParseException`. */
  def zonedDateTime(c: Config, path: String): ZonedDateTime =
    ZonedDateTime.parse(c.getString(path))

  def optLocalDate(c: Config, path: String): Option[LocalDate] =
    optString(c, path).map(LocalDate.parse(_))

  def configs(c: Config, path: String): Seq[Config] =
    c.getConfigList(path).asScala.toList

  private def optional[A](c: Config, path: String)(read: => A): Option[A] =
    if (c.hasPath(path)) Some(read) else None
}
