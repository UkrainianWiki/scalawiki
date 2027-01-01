package org.scalawiki

import org.specs2.mutable.Specification

class LoginInfoSpec extends Specification {

  private val own = Map("SCALAWIKI_LOGIN" -> "ExampleBot", "SCALAWIKI_PASSWORD" -> "a")
  private val other =
    Map("MEDIAWIKI4S_BOT_USER" -> "ExampleUser@bot", "MEDIAWIKI4S_BOT_PASSWORD" -> "b")

  private def from(env: Map[String, String], anonymous: Boolean = false) =
    LoginInfo.from(env, anonymous)

  "LoginInfo" should {
    "come from scalawiki's variables first" in {
      from(own ++ other) must beSome(LoginInfoValue("ExampleBot", "a"))
    }

    "come from mediawiki4s's when both of its own are unset or empty" in {
      from(other) must beSome(LoginInfoValue("ExampleUser@bot", "b"))
      from(other ++ own.map { case (name, _) => name -> "" }) must
        beSome(LoginInfoValue("ExampleUser@bot", "b"))
    }

    "not mix the two" in {
      from(other + ("SCALAWIKI_LOGIN" -> "ExampleBot")) must beNone
      from(other - "MEDIAWIKI4S_BOT_PASSWORD") must beNone
    }

    "be none in an anonymous process" in {
      from(own, anonymous = true) must beNone
      from(other, anonymous = true) must beNone
    }

    "be none without variables" in {
      from(Map.empty) must beNone
    }
  }
}
