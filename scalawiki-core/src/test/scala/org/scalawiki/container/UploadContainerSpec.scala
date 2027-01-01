package org.scalawiki.container

import java.nio.file.Files

class UploadContainerSpec extends ContainerSpec {

  private def upload(name: String, seed: Int, ignoreWarnings: Boolean = false) =
    wiki.exampleBot.page(name).upload(png(seed).toString, ignoreWarnings = ignoreWarnings)

  "an upload" should {
    "publish a picture with a Cyrillic name, its text and its comment" in {
      val name = "Проба їжака.png"
      val file = png(1)
      now(
        wiki.exampleBot
          .page(name)
          .upload(file.toString, Some("Опис & файлу"), Some("коментар до файлу"))
      ) must beSaved

      wiki.files(name).map(f => (f.size, f.mime, f.comment)) ===
        Seq((Files.size(file).toInt, "image/png", "коментар до файлу"))
      wiki.texts(s"File:$name") === Seq("Опис & файлу")
    }

    "publish a name with a quotation mark" in {
      now(upload("""Say "a".png""", 2)) must beSaved
      wiki.files("""Say "a".png""") must haveSize(1)
    }

    "fail over another file of the name, unless warnings are ignored" in {
      now(upload("Upload exists.png", 3)) must beSaved
      val first = wiki.files("Upload exists.png")

      upload("Upload exists.png", 4) must failWith("upload-warning", "exists")
      wiki.files("Upload exists.png") === first

      now(upload("Upload exists.png", 4, ignoreWarnings = true)) must beSaved
      val both = wiki.files("Upload exists.png")
      both must haveSize(2)
      both.last === first.head
      both.map(_.sha1).distinct must haveSize(2)
    }

    "fail when the wiki has the same file under the name" in {
      now(upload("Upload same.png", 5)) must beSaved
      upload("Upload same.png", 5) must failWith("upload-warning", "nochange")
      wiki.files("Upload same.png") must haveSize(1)
    }
  }
}
