package org.scalawiki.container

import org.scalawiki.dto.MwException
import org.scalawiki.{ActionLibrary, MwBot}

class MessageContainerSpec extends ContainerSpec {

  private lazy val library = new ActionLibrary { def bot: MwBot = wiki.exampleBot }

  "a message" should {
    "add one section to the talk page" in {
      now(library.message("ExampleReader", "Перша тема", "Привіт")) must beSaved
      now(library.message("ExampleReader", "Друга тема", "Знову")) must beSaved

      wiki.texts("User talk:ExampleReader") === Seq(
        "== Перша тема ==\nПривіт\n\n== Друга тема ==\nЗнову",
        "== Перша тема ==\nПривіт"
      )
    }
  }

  "an email" should {
    "arrive once, with its subject and text" in {
      wiki.newAccount("ExampleMailed", email = "mailed@example.org")

      library.email("ExampleMailed", "Тема листа", "Текст & 100%\nдругий рядок")

      val Seq(mail) = wiki.mails("mailed@example.org"): @unchecked
      mail.subject === "Тема листа"
      mail.body must startWith("Текст & 100%\nдругий рядок")
    }

    "fail for an account without an address" in {
      library.email("ExampleUser", "subject", "text") must throwA[MwException].like {
        case e: MwException => e.code === "noemailtext"
      }
    }

    "fail when the wiki could not hand it over" in {
      wiki.newAccount("ExampleUnreached", email = "refused@example.org")

      library.email("ExampleUnreached", "subject", "text") must throwA[MwException].like {
        case e: MwException => e.code === "php-mail-error"
      }
    }
  }
}
