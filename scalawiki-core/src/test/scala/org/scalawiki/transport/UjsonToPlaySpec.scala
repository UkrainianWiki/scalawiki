package org.scalawiki.transport

import org.specs2.mutable.Specification
import play.api.libs.json._

class UjsonToPlaySpec extends Specification {

  private def convert(json: String): JsValue = UjsonToPlay(ujson.read(json))

  "UjsonToPlay" should {
    "keep the order of an object's keys" in {
      val keys = Seq("zeta", "alpha", "30", "4", "mid", "beta", "omega", "1")
      val json = keys.map(key => s""""$key":true""").mkString("{", ",", "}")

      convert(json).as[JsObject].keys.toSeq === keys
      Json.stringify(convert(json)) === json
    }

    "keep the largest exact whole number whole" in {
      val number = convert("9007199254740991")

      number.as[Long] === 9007199254740991L
      number.as[JsNumber].value.toString === "9007199254740991"
    }

    "write whole numbers without an exponent" in {
      convert("10000000").as[JsNumber].value.toString === "10000000"
      convert("-20000000000").as[JsNumber].value.toString === "-20000000000"
      convert("0").as[JsNumber].value.toString === "0"
    }

    "convert each kind of value" in {
      convert("1.5") === JsNumber(BigDecimal("1.5"))
      convert("true") === JsTrue
      convert("false") === JsFalse
      convert("null") === JsNull
      convert("\"\"") === JsString("")
      convert("\"Київ\"") === JsString("Київ")
      convert("{}") === Json.obj()
      convert("[]") === Json.arr()
    }

    "convert nested arrays" in {
      convert("""[[1,[2]],[],{"a":[null]}]""") ===
        Json.arr(Json.arr(1, Json.arr(2)), Json.arr(), Json.obj("a" -> Json.arr(JsNull)))
    }

    "not overflow the stack on 1,000 levels" in {
      val levels = 1000
      val deep = (1 to levels).foldLeft(ujson.Num(1): ujson.Value) { (inner, level) =>
        if (level % 2 == 0) ujson.Arr(inner) else ujson.Obj("a" -> inner)
      }

      def depth(json: JsValue, seen: Int): Int = json match {
        case JsArray(items)   => depth(items.head, seen + 1)
        case JsObject(fields) => depth(fields("a"), seen + 1)
        case _                => seen
      }
      depth(UjsonToPlay(deep), 0) === levels
    }
  }
}
