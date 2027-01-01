package org.scalawiki.util

import ua.org.wikimedia.mediawiki4s.testkit.{Reply, Step}

/** One request that a stubbed bot expects, and the answer to it; `null` stands for HTTP 404.
  *
  * @param queryParam
  *   the parameters as the caller gives them; those that the client adds to each request are
  *   expected too ([[step]]), and the `format` and `utf8` of old stubs are not
  * @param session
  *   whether the request is one of mediawiki4s's session, which scalawiki adds nothing to
  */
case class HttpStub(
    queryParam: Map[String, String],
    response: String,
    path: String = HttpStub.ApiPath,
    status: Int = 200,
    session: Boolean = false
) {

  /** The stub as a step of mediawiki4s's scripted backend. */
  def step: Step = {
    val reply = Option(response).fold(Reply.status(404))(Reply.status(status, _))
    if (path == HttpStub.ApiPath) Step.api(apiParams.toSeq*)(reply)
    else Step.exact(queryParam.toSeq*)(reply)
  }

  private def apiParams: Map[String, String] = {
    val params = queryParam - "format" - "utf8"
    val isQuery = params.get("action").contains("query")
    if (isQuery && !session) Map("indexpageids" -> "1") ++ params else params
  }
}

object HttpStub {

  val ApiPath = "/w/api.php"

  /** The session's request for the token of a type, answered with `token`. */
  def token(token: String, tokenType: String = "csrf"): HttpStub = {
    val answer = ujson.Obj(
      "batchcomplete" -> true,
      "query" -> ujson.Obj("tokens" -> ujson.Obj(s"${tokenType}token" -> token))
    )
    HttpStub(
      Map("action" -> "query", "meta" -> "tokens", "type" -> tokenType),
      ujson.write(answer),
      session = true
    )
  }
}
