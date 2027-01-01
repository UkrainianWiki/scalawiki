package org.scalawiki.dto

import org.specs2.mutable.Specification

class MwExceptionSpec extends Specification {

  "the line of an MwException" should {
    "have the code and the text without line breaks" in {
      MwException("429", " Too\n  many\trequests\n").line === "429: Too many requests"
    }

    "show at most 300 characters of the text" in {
      MwException("429", "x" * 300).line === "429: " + "x" * 300
      MwException("429", "x" * 301).line === "429: " + "x" * 300 + "…"
    }
  }
}
