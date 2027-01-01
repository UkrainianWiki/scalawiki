package org.scalawiki.transport

import org.scalawiki.dto.MwException
import org.scalawiki.util.TestUtils
import org.specs2.mutable.Specification
import ua.org.wikimedia.mediawiki4s.modules.EditError
import ua.org.wikimedia.mediawiki4s.{ApiError, DecodeError, HttpError, LoginFailed, RetriesExhausted}

class WikiErrorsSpec extends Specification {

  private def convert(error: Throwable, params: Map[String, String] = Map.empty): MwException =
    WikiErrors.toMwException(error, params) match {
      case e: MwException =>
        // every one keeps what it was made of
        require(e.getCause eq error, s"the cause is ${e.getCause}")
        e
      case other => throw new AssertionError(s"not an MwException: $other")
    }

  private def causedBy[E <: Throwable](error: E, cause: Throwable): E = {
    error.initCause(cause)
    error
  }

  "WikiErrors" should {
    "give an API error its code and text" in {
      val e = convert(ApiError("maxlag", "x"))
      e === MwException("maxlag", "x")
      e.transient must beTrue
    }

    "look into exhausted retries" in {
      val e = convert(RetriesExhausted(10, ApiError("ratelimited", "too fast")))
      e === MwException("ratelimited", "too fast")
      e.transient must beTrue
    }

    "keep the code behind an edit error" in {
      val e = convert(
        causedBy(EditError.Conflict("deleted"), ApiError("pagedeleted", "deleted"))
      )
      e === MwException("pagedeleted", "deleted")
      e.conflict must beTrue

      val exists = convert(
        causedBy(EditError.AlreadyExists("there"), ApiError("articleexists", "there"))
      )
      exists.code === "articleexists"
      exists.conflict must beTrue

      convert(EditError.Other(ApiError("badtoken", "old"))).code === "badtoken"
    }

    "give an edit error without a cause the code of its kind" in {
      convert(EditError.Conflict("x")).conflict must beTrue
      convert(EditError.AlreadyExists("x")).conflict must beTrue
      convert(EditError.ReadOnly(10)).code === "readonly"
      convert(EditError.ReadOnly(10)).transient must beTrue
      convert(EditError.RateLimited(10)).code === "ratelimited"
    }

    "give an HTTP error its status and the text of the page's first code element" in {
      val html = TestUtils.resourceAsString("/org/scalawiki/Wikimedia Error.html")
      val e = convert(RetriesExhausted(10, HttpError(503, None, html)))
      e.code === "503"
      e.info must contain("Error: 503, Service Unavailable")
      e.info must not(contain("<"))
    }

    "give an HTTP error without a code element its body" in {
      convert(HttpError(502, None, "no gateway")) === MwException("502", "no gateway")
    }

    "give a refused login its result" in {
      convert(LoginFailed("Failed", Some("wrong"))) === MwException("login-Failed", "wrong")
      convert(LoginFailed("Throttled", None)).code === "login-Throttled"
    }

    "return anything else unchanged" in {
      val io = new java.io.IOException("reset")
      val decode = DecodeError("the response is not JSON", io)
      val exhausted = RetriesExhausted(3, io)
      val own = MwException("maxlag", "x")
      forall(Seq(io, decode, exhausted, own, new IllegalStateException("x"))) { error =>
        WikiErrors.toMwException(error, Map("a" -> "b")) must beTheSameAs(error)
      }
    }

    "keep the parameters, but for the values of secret ones" in {
      val params = Map(
        "action" -> "edit",
        "token" -> "cafebabe",
        "lgtoken" -> "cafebabe",
        "lgPassword" -> "swordfish"
      )
      val e = convert(ApiError("badtoken", "old"), params)
      e.params("action") === "edit"
      e.params.keySet === params.keySet
      e.toString must not(contain("cafebabe"))
      e.toString must not(contain("swordfish"))
    }
  }
}
