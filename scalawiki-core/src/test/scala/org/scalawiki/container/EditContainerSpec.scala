package org.scalawiki.container

import org.scalawiki.MwBot
import org.scalawiki.edit.{PageUpdateTask, PageUpdater}

import java.time.{ZoneOffset, ZonedDateTime}
import java.util.concurrent.atomic.AtomicInteger

class EditContainerSpec extends ContainerSpec {

  private def edit(title: String, text: String) = now(wiki.exampleBot.page(title).edit(text))

  "an edit" should {
    "be saved as given, as a bot's" in {
      val title = "Сторінка (проба) «їжак» & 100% + ?"
      val text = "Текст & = + 100% \n<nowiki>'''</nowiki> | {{!}} \"ґанок\" 🦔"

      now(wiki.exampleBot.page(title).edit(text, Some("опис & зміни"))) must beSaved

      wiki.revisions(title).map(r => (r.user, r.comment, r.text)) ===
        Seq(("ExampleBot", "опис & зміни", text))
      wiki.botFlags(title) must be_==(Seq(true)).eventually
    }

    "make no revision when it changes nothing" in {
      edit("Unchanged", "text")
      edit("Unchanged", "text") must beSaved
      wiki.texts("Unchanged") === Seq("text")
    }

    "blank the page when its text is empty" in {
      edit("Blanked", "text")
      edit("Blanked", "") must beSaved
      wiki.texts("Blanked") === Seq("", "text")
    }

    "change one section and leave the others" in {
      edit("Sections", "top\n\n== A ==\na\n\n== B ==\nb\n\n== C ==\nc")
      now(wiki.exampleBot.page("Sections").edit("== B ==\nnew", section = Some("2"))) must beSaved
      wiki.texts("Sections").head === "top\n\n== A ==\na\n\n== B ==\nnew\n\n== C ==\nc"
    }

    "fail over a stale revision, and leave the page as it is" in {
      edit("Conflict", "one")
      val stale = wiki.revisions("Conflict").head.id
      wiki.isPastSecondOf("Conflict") must beTrue.eventually
      now(wiki.admin.page("Conflict").edit("two"))

      wiki.exampleBot.page("Conflict").edit("three", baseRevId = Some(stale)) must
        failWith("editconflict")
      wiki.texts("Conflict") === Seq("two", "one")
    }

    "not bring back a page that was deleted since" in {
      val before = ZonedDateTime.now(ZoneOffset.UTC).minusMinutes(1)
      edit("Deleted", "one")
      val params = Map("action" -> "delete", "title" -> "Deleted", "token" -> wiki.admin.token)
      now(wiki.admin.post(params))

      wiki.exampleBot.page("Deleted").edit("two", startTimestamp = Some(before)) must
        failWith("pagedeleted")
      wiki.revisions("Deleted") must beEmpty
    }
  }

  "PageUpdater" should {
    "read the page again after a lost race, and save both changes" in {
      edit("Race", "state=old")
      edit("Race, quiet", "state=old")
      wiki.isPastSecondOf("Race") must beTrue.eventually
      val calls = new AtomicInteger
      val task = new PageUpdateTask {
        val host = WikiContainer.Host
        val titles = Seq("Race", "Race, quiet")
        def updatePage(title: String, text: String): (String, String) = {
          // someone saves the same line between the read and the edit, the first time
          if (calls.incrementAndGet() == 1)
            now(wiki.admin.page(title).edit(text + "; note=theirs"))
          (text.replace("state=old", "state=new"), "a new state")
        }
      }
      val updater = new PageUpdater(task) {
        override implicit def bot: MwBot = wiki.exampleBot
      }

      now(updater.update()).map { case (title, result) => title -> result.isSuccess } ===
        Seq("Race" -> true, "Race, quiet" -> true)

      calls.get === 3
      wiki.texts("Race") === Seq("state=new; note=theirs", "state=old; note=theirs", "state=old")
      wiki.texts("Race, quiet") === Seq("state=new", "state=old")
    }
  }
}
