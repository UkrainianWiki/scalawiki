package org.scalawiki.container

import org.scalawiki.dto.MwException
import org.specs2.matcher.Matcher
import org.specs2.mutable.Specification

import java.awt.image.BufferedImage
import java.nio.file.{Files, Path}
import javax.imageio.ImageIO
import scala.concurrent.duration._
import scala.concurrent.{Await, Future}
import scala.jdk.CollectionConverters._
import scala.util.Using

/** A spec that runs bots against a real MediaWiki in Docker, only with
  * `-Dscalawiki.container=true`. The wiki is one for all the specs of a module, so each example
  * uses page names of its own.
  */
trait ContainerSpec extends Specification {

  sequential

  skipAllUnless(WikiContainer.isEnabled)

  lazy val wiki: WikiContainer = WikiContainer()

  def now[T](work: Future[T]): T = Await.result(work, 2.minutes)

  /** What an edit or an upload that is saved completes with. */
  val beSaved: Matcher[Any] = be_==("Success")

  /** Fails with an [[MwException]] of this code, whose text from the wiki has `info` in it. */
  def failWith(code: String, info: String = ""): Matcher[Future[Any]] = (work: Future[Any]) =>
    now(work) must throwA[MwException].like { case e: MwException =>
      (e.code === code).and(e.info must contain(info))
    }

  /** Gives a directory to `body`, and removes it with all that is in it. */
  def withTempDir[T](name: String)(body: Path => T): T = {
    val dir = Files.createTempDirectory(name)
    try body(dir)
    finally {
      val all = Using.resource(Files.walk(dir))(_.iterator.asScala.toVector)
      all.reverse.foreach(Files.delete)
    }
  }

  /** A small picture; another `seed` gives another file. */
  def png(seed: Int): Path = {
    val size = 20
    val image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
    for (x <- 0 until size; y <- 0 until size) image.setRGB(x, y, seed * 7919 ^ (x * 7 + y * 131))
    val file = Files.createTempFile("container-spec", ".png")
    file.toFile.deleteOnExit()
    ImageIO.write(image, "png", file.toFile)
    file
  }
}
