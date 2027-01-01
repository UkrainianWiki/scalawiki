package org.scalawiki.transport

import play.api.libs.json._

/** mediawiki4s's JSON tree as Play's, value by value: the text of an answer is not written and
  * parsed again, which would hold a third copy of it.
  */
private[scalawiki] object UjsonToPlay {

  /** The largest whole number below which a `Double`, ujson's number, holds each one exactly. */
  private val MaxExact = 9007199254740992.0

  def apply(value: ujson.Value): JsValue = value match {
    case ujson.Str(text)  => JsString(text)
    case ujson.Num(n)     => JsNumber(number(n))
    case ujson.Bool(flag) => JsBoolean(flag)
    case ujson.Null       => JsNull
    case ujson.Arr(items) =>
      val converted = IndexedSeq.newBuilder[JsValue]
      converted.sizeHint(items.size)
      val each = items.iterator
      while (each.hasNext) converted += apply(each.next())
      JsArray(converted.result())
    case ujson.Obj(fields) =>
      val converted = Seq.newBuilder[(String, JsValue)]
      val each = fields.iterator
      while (each.hasNext) {
        val (key, field) = each.next()
        converted += key -> apply(field)
      }
      JsObject(converted.result())
  }

  /** A whole number without an exponent, so that its text is the one the wiki sent. */
  private def number(n: Double): BigDecimal =
    if (n.isWhole && math.abs(n) < MaxExact) BigDecimal(n.toLong) else BigDecimal(n)
}
