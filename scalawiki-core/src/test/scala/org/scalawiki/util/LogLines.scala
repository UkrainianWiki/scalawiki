package org.scalawiki.util

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.{Level, Logger}
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._

object LogLines {

  /** What the logger of the class logs, at `INFO` and above, while `body` runs. */
  def of(logged: Class[?])(body: => Any): Seq[String] =
    events(logged.getName)(body).map(_.getFormattedMessage)

  /** The same with level and throwable, for a logger given by its name. */
  def events(name: String)(body: => Any): Seq[ILoggingEvent] = {
    val logger = LoggerFactory.getLogger(name).asInstanceOf[Logger]
    val level = logger.getLevel
    val appender = new ListAppender[ILoggingEvent]
    appender.start()
    logger.setLevel(Level.INFO)
    logger.addAppender(appender)
    try body
    finally {
      logger.detachAppender(appender)
      logger.setLevel(level)
    }
    appender.list.asScala.toList
  }
}
