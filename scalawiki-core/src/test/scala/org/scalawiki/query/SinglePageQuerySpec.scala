package org.scalawiki.query

import org.mockito.Mockito
import org.specs2.mutable.Specification

/** What the trait itself promises, to whoever reads it or implements it. */
class SinglePageQuerySpec extends Specification {

  /** An implementation that gives the parameters no defaults of its own. */
  private def page: SinglePageQuery =
    Mockito.mock(classOf[SinglePageQuery], Mockito.CALLS_REAL_METHODS)

  "a page" should {
    "not ignore the warnings of an upload by default" in {
      val asked = page
      asked.upload("Example.jpg")
      Mockito.verify(asked).upload("Example.jpg", None, None, ignoreWarnings = false)
      ok
    }

    "have the default of its implementation for `multi`" in {
      val asked = page
      asked.edit("text")
      Mockito.verify(asked).edit("text", None, None, None, multi = false, None, None, None)
      ok
    }
  }
}
