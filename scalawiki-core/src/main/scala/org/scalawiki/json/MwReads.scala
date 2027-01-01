package org.scalawiki.json

import org.scalawiki.dto._
import play.api.libs.functional.syntax._
import play.api.libs.json._

object MwReads {

  def editResponseReads: Reads[String] = (__ \ "edit" \ "result").read[String]

  /** The whole of an edit's answer, which has a result. */
  private[scalawiki] def editReads: Reads[JsObject] =
    (__ \ "edit").read(using Reads.of[JsObject].filter(edit => (edit \ "result").isDefined))

  def uploadResponseReads: Reads[String] =
    (__ \ "upload" \ "result").read[String]

  def siteInfoReads: Reads[String] =
    (__ \ "query" \ "general" \ "generator").read[String]

  /** The error of an answer: `error: {code, info}`, or the first of `errors: [{code, text}]`,
    * which `errorformat=plaintext` gives.
    */
  def errorReads: Reads[MwException] = {
    val single: Reads[MwException] = (
      (__ \ "error" \ "code").read[String] and
        (__ \ "error" \ "info").read[String]
    )((code, info) => MwException.apply(code, info))
    val listed: Reads[MwException] = (
      ((__ \ "errors")(0) \ "code").read[String] and
        ((__ \ "errors")(0) \ "text").read[String]
    )((code, text) => MwException.apply(code, text))
    single orElse listed
  }
}
