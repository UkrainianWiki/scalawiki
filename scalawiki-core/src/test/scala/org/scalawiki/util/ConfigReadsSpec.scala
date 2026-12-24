package org.scalawiki.util

import java.time.format.DateTimeParseException
import java.time.{LocalDate, ZonedDateTime}

import com.typesafe.config.{ConfigException, ConfigFactory}
import org.specs2.mutable.Specification

class ConfigReadsSpec extends Specification {

  private val config = ConfigFactory.parseString("""
    num = 123
    str = "2013-01-05T12:00:00Z"
    invalid = "invalid"
    date = "2013-01-05"
    nothing = null
    text = "a"
    texts = ["a", "b"]
    ints = [1, 2]
    words = ["a"]
    obj = {a = 1}
    objs = [{a = 1}, {a = 2}]
    """)

  "optString" should {
    "read a present value" in {
      ConfigReads.optString(config, "text") === Some("a")
    }
    "be None for a missing path or null" in {
      ConfigReads.optString(config, "missing") === None
      ConfigReads.optString(config, "nothing") === None
    }
    "refuse a value of the wrong type" in {
      ConfigReads.optString(config, "obj") must throwA[ConfigException.WrongType]
    }
  }

  "optStrings" should {
    "read a present value" in {
      ConfigReads.optStrings(config, "texts") === Some(Seq("a", "b"))
    }
    "be None for a missing path or null" in {
      ConfigReads.optStrings(config, "missing") === None
      ConfigReads.optStrings(config, "nothing") === None
    }
    "refuse a value of the wrong type" in {
      ConfigReads.optStrings(config, "text") must throwA[ConfigException.WrongType]
    }
  }

  "optInts" should {
    "read a present value" in {
      ConfigReads.optInts(config, "ints") === Some(Seq(1, 2))
    }
    "be None for a missing path or null" in {
      ConfigReads.optInts(config, "missing") === None
      ConfigReads.optInts(config, "nothing") === None
    }
    "refuse a value of the wrong type" in {
      ConfigReads.optInts(config, "words") must throwA[ConfigException.WrongType]
    }
  }

  "zonedDateTime" should {
    "read an ISO-8601 string" in {
      ConfigReads.zonedDateTime(config, "str") === ZonedDateTime.parse("2013-01-05T12:00:00Z")
    }
    "refuse a number" in {
      ConfigReads.zonedDateTime(config, "num") must throwA[DateTimeParseException]
    }
    "refuse an invalid string" in {
      ConfigReads.zonedDateTime(config, "invalid") must throwA[DateTimeParseException]
    }
  }

  "optLocalDate" should {
    "read a present value" in {
      ConfigReads.optLocalDate(config, "date") === Some(LocalDate.of(2013, 1, 5))
    }
    "be None for a missing path or null" in {
      ConfigReads.optLocalDate(config, "missing") === None
      ConfigReads.optLocalDate(config, "nothing") === None
    }
    "refuse a value of the wrong type" in {
      ConfigReads.optLocalDate(config, "obj") must throwA[ConfigException.WrongType]
    }
    "refuse an invalid string" in {
      ConfigReads.optLocalDate(config, "invalid") must throwA[DateTimeParseException]
    }
  }

  "configs" should {
    "read a list of objects" in {
      ConfigReads.configs(config, "objs").map(_.getInt("a")) === Seq(1, 2)
    }
    "refuse a missing path" in {
      ConfigReads.configs(config, "missing") must throwA[ConfigException.Missing]
    }
  }
}
