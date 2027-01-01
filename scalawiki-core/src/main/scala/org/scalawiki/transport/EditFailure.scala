package org.scalawiki.transport

import play.api.libs.json._

/** An edit that the wiki answered without an error and did not save: its result is not `Success`.
  * An extension refuses so, and says why beside the result, in members of its own.
  */
private[scalawiki] object EditFailure {

  val Code = "edit-failure"

  private val MostShown = 500

  private val TextNames = Set("text", "wikitext")

  /** The result and what else the wiki said, as JSON and at most [[MostShown]] characters of it.
    * The values of secret members and of those that may hold the text of the page are not shown.
    *
    * @param edit
    *   the member `edit` of the answer
    */
  def info(edit: JsValue): String = {
    val result = (edit \ "result").asOpt[String].getOrElse("")
    val rest = edit.asOpt[JsObject].fold(JsObject.empty)(_ - "result")
    val said = if (rest.keys.isEmpty) "" else s": ${shortened(Json.stringify(redacted(rest)))}"
    s"action=edit answered result=$result$said"
  }

  private def redacted(value: JsValue): JsValue = value match {
    case JsObject(members) =>
      JsObject(members.toSeq.map { case (name, member) =>
        val hidden = Secrets.isSecret(name) || TextNames(name)
        name -> (if (hidden) JsString(Secrets.Redacted) else redacted(member))
      })
    case JsArray(items) => JsArray(items.map(redacted))
    case other          => other
  }

  private def shortened(json: String): String =
    if (json.length <= MostShown) json else json.take(MostShown) + "…"
}
