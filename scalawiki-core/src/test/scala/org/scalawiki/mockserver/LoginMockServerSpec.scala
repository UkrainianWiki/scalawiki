package org.scalawiki.mockserver

class LoginMockServerSpec extends BaseMockServerSpec {

  val (user, absentUser) = ("ExampleBot", "absentUser")
  val (password, wrongPassword) = ("not-a-real-password", "wrongPassword")
  val loginToken = "token-value+\\"

  def withCredentials(user: String, password: String) =
    Map(
      "action" -> "login",
      "format" -> "json",
      "lgname" -> user,
      "lgpassword" -> password,
      "lgtoken" -> loginToken
    )

  val loginSuccess =
    """{"login":{"result":"Success","lguserid":1,"lgusername":"ExampleBot"}}"""

  val identity =
    """{"query":{"userinfo":{"id":1,"name":"ExampleBot","groups":["user"],"rights":["read"]}}}"""

  def result(code: String) = s"""{"login":{"result":"$code"}}"""

  def stubToken(): Unit =
    stubGet(
      Map("action" -> "query", "meta" -> "tokens", "type" -> "login"),
      """{"query":{"tokens":{"logintoken":"token-value+\\"}}}"""
    )

  "login" should {
    "succesfully login ExampleBot" in {
      stubToken()
      stubOk(withCredentials(user, password), loginSuccess)
      stubGet(Map("action" -> "query", "meta" -> "userinfo"), identity)

      login(getBot, user, password) === "Success"
    }
  }

  "login" should {
    "reject login ExampleBot with wrong passwd" in {
      stubToken()
      stubOk(withCredentials(user, wrongPassword), result("WrongPass"))

      login(getBot, user, wrongPassword) === "WrongPass"
    }
  }

  "login" should {
    "reject login of wrong user" in {
      stubToken()
      stubOk(withCredentials(absentUser, wrongPassword), result("NotExists"))

      login(getBot, absentUser, wrongPassword) === "NotExists"
    }
  }

}
