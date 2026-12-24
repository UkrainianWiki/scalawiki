package org.scalawiki.bots

import scala.compiletime.uninitialized
import java.nio.file.FileSystem

import better.files.Dsl._
import better.files.{File => SFile}
import com.google.common.jimfs.{Configuration, Jimfs}
import org.specs2.mutable.Specification
import org.specs2.specification.BeforeEach
import org.specs2.specification.core.Fragments

class FileUtilsSpec extends Specification with BeforeEach {

  var fs: FileSystem = uninitialized
  var sep: String = uninitialized
  var root: SFile = uninitialized

  sequential

  override def before: Fragments = Fragments(fragmentFactory.step {
    fs = Jimfs.newFileSystem(Configuration.forCurrentPlatform())
    root = mkdir(SFile(fs.getPath(".")) / "parent")
  })

  "backup name" should {
    "give 1st with ext" in {
      val file = (root / "test.txt").createIfNotExists()

      FileUtils.backupName(file) === "test.txt.1"
    }

    "give 1st no ext" in {
      val file = (root / "test").createIfNotExists()

      FileUtils.backupName(file) === "test.1"
    }
  }

  "writeWithBackup" should {
    "backup file" in {
      val file = (root / "test.txt").overwrite("text1")

      FileUtils.writeWithBackup(file, "text2")

      file.contentAsString === "text2"
      (root / "test.txt.1").contentAsString === "text1"
    }

    "do not backup unchanged file" in {
      val file = (root / "test.txt").overwrite("text1")

      FileUtils.writeWithBackup(file, "text1")

      file.contentAsString === "text1"
      (root / "test.txt.1").exists === false
    }
  }
}
