package org.scalawiki.container

import org.scalawiki.util.DryRun
import org.scalawiki.{ActionLibrary, MwBot}

import java.nio.file.Files

class DryRunContainerSpec extends ContainerSpec {

  "a dry run" should {
    "write its files and leave the wiki unchanged" in {
      val library = new ActionLibrary { def bot: MwBot = wiki.exampleBot }
      wiki.newAccount("ExampleDry", email = "dry@example.org")
      now(wiki.exampleBot.page("Dry").edit("before"))

      withTempDir("container-dry-run") { dir =>
        DryRun.enable(dir.toString)
        try {
          now(wiki.exampleBot.page("Dry").edit("after")) must beSaved
          now(library.message("ExampleDry", "subject", "a message")) must beSaved
          now(wiki.exampleBot.page("Dry.png").upload(png(1).toString)) must beSaved
          library.email("ExampleDry", "subject", "text")
          DryRun.skippedCount === 4L
        } finally DryRun.reset()

        def saved(file: String) = Files.readString(dir.resolve("localhost").resolve(file))
        saved("Dry.wiki") === "after"
        saved("User_talk_ExampleDry.wiki") === "a message"
      }
      wiki.texts("Dry") === Seq("before")
      wiki.revisions("User talk:ExampleDry") must beEmpty
      wiki.files("Dry.png") must beEmpty
      wiki.mails("dry@example.org") must beEmpty
    }
  }
}
