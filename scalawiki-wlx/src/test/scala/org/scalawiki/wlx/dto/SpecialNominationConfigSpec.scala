package org.scalawiki.wlx.dto

import com.typesafe.config.ConfigFactory
import org.specs2.mutable.Specification

class SpecialNominationConfigSpec extends Specification {

  private def nominations(hocon: String): Seq[SpecialNomination] =
    SpecialNomination.fromConfig(ConfigFactory.parseString(hocon))

  "fromConfig" should {

    "read a nomination with only a name" in {
      nominations("""nominations = [{name = "Example"}]""") === Seq(
        SpecialNomination("Example", listTemplate = None, pages = Nil)
      )
    }

    "read every field" in {
      val read = nominations("""nominations = [{
        name = "Example"
        listTemplate = "Example row"
        pages = ["A", "B"]
        years = [2024, 2025]
        fileTemplate = "Example-file"
        mediaType = "video"
        idPrefix = "X-"
      }]""")

      read === Seq(
        SpecialNomination(
          "Example",
          listTemplate = Some("Example row"),
          pages = Seq("A", "B"),
          years = Seq(2024, 2025),
          cities = Nil,
          fileTemplate = Some("Example-file"),
          mediaType = Some("video"),
          idPrefix = Some("X-")
        )
      )
    }

    "read cities" in {
      val read = nominations(
        """nominations = [{name = "Example", cities = [{name = "Львів", code = "46101"}]}]"""
      )

      read.map(_.cities.map(city => (city.name, city.code))) === Seq(Seq(("Львів", "46101")))
      read.map(_.copy(cities = Nil)) === Seq(
        SpecialNomination("Example", listTemplate = None, pages = Nil)
      )
    }

    "read empty pages as Nil" in {
      nominations("""nominations = [{name = "Example", pages = []}]""").head.pages === Nil
    }

    "refuse an unknown mediaType, naming the nomination" in {
      nominations("""nominations = [{name = "Example", mediaType = "audio"}]""") must
        throwA[IllegalArgumentException].like { case e =>
          e.getMessage must contain("Unknown mediaType 'audio'")
          e.getMessage must contain("Example")
        }
    }

    "give nothing without a nominations key" in {
      nominations("other = 1") === Seq.empty
    }
  }

  "load" should {

    "give the nominations of wlm_ua.conf" in {
      SpecialNomination.load("wlm_ua.conf").map(n => (n.name, n.idPrefix)) === Seq(
        ("Музичні пам'ятки в Україні", None),
        ("Пам'ятки дерев'яної архітектури України", Some("96")),
        ("Замки і фортеці України", None),
        ("Кримськотатарські пам'ятки в Україні", None),
        ("Пам'ятки національно-визвольної боротьби", None),
        ("Грецькі пам'ятки в Україні", None),
        ("Вірменські пам'ятки в Україні", None),
        ("Бібліотеки", None),
        ("Українські пам'ятки Першої світової війни", None),
        ("Цивільні споруди доби Гетьманщини", None),
        ("Млини", Some("88")),
        ("Єврейська спадщина", Some("99")),
        ("Німецька спадщина", Some("94")),
        ("Плівка 2022", None),
        ("Плівка 2023", None),
        ("Плівка 2024", None),
        ("Плівка 2025", None),
        ("Екстер'єри 2023", None),
        ("Інтер'єри 2023", None),
        ("Екстер'єри 2024", None),
        ("Екстер'єри 2025", None),
        ("Інтер'єри 2024", None),
        ("Інтер'єри 2025", None),
        ("Плівка 2026", None),
        ("Екстер'єри 2026", None),
        ("Інтер'єри 2026", None),
        ("Віа Регіа", None),
        ("Квіти України", Some("98")),
        ("Національно-визвольні", Some("97")),
        ("Пам'ятки Подесення", Some("95")),
        ("Аерофото", None),
        ("Харків", None),
        ("Війна руйнує пам'ятки", Some("00")),
        ("Польська спадщина", Some("93")),
        ("Болгарська спадщина", Some("92")),
        ("Чеська спадщина", Some("90")),
        ("Відео", None)
      )
    }
  }
}
