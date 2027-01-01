package org.scalawiki

import org.specs2.mutable.Specification

class MwBotLogSpec extends Specification {

  "MwBot.log" should {
    // scripts/compare/summarize.py reads the request lines of this logger
    "be the SLF4J logger of MwBotImpl" in {
      new MwBotImpl("example.org").log.getName === "org.scalawiki.MwBotImpl"
    }
  }
}
