package org.scalawiki.bots

import org.scalawiki.MwBot
import org.scalawiki.container.{Account, WikiContainer}

import java.nio.file.{Files, Path, Paths}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters._
import scala.util.Try

/** Runs the real `main` of a bot in a JVM of its own, against the container. */
object BotProcess {

  case class Ended(status: Int, output: String)

  /** Long for a small run on a busy machine; a program that does not end by itself reaches it. */
  private val LimitMinutes = 3L

  private val Login = "SCALAWIKI_LOGIN"
  private val Password = "SCALAWIKI_PASSWORD"

  /** Runs [[main]] there and waits for its end.
    *
    * The JVM has nothing of this one's environment; its login comes from the container, and it
    * knows no host but this machine.
    *
    * @param dir
    *   the working directory
    * @param args
    *   the arguments of the bot's `main`
    * @param settings
    *   system properties, which go before what a bot's `.conf` says
    */
  def run(
      wiki: WikiContainer,
      account: Account,
      dir: Path,
      args: Seq[String],
      settings: Map[String, String]
  ): Ended = {
    val output = Files.createTempFile("bot-process", ".log")
    output.toFile.deleteOnExit()
    val java = Paths.get(sys.props("java.home"), "bin", "java").toString
    val properties = settings ++ Map(
      "jdk.net.hosts.file" -> sys.props("jdk.net.hosts.file"),
      "file.encoding" -> "UTF-8",
      "sun.stdout.encoding" -> "UTF-8",
      // for the command line itself, which has Cyrillic in the settings
      "sun.jnu.encoding" -> "UTF-8"
    )
    val command = Seq(java, "-cp", sys.props("java.class.path")) ++
      properties.map { case (name, value) => s"-D$name=$value" } ++
      Seq("org.scalawiki.bots.BotProcess", wiki.port.toString) ++ args

    val builder = new ProcessBuilder(command.asJava)
      .directory(dir.toFile)
      .redirectErrorStream(true)
      .redirectOutput(output.toFile)
    val environment = builder.environment()
    environment.clear()
    environment.put("LC_ALL", "C.UTF-8")
    environment.put(Login, account.login)
    environment.put(Password, account.password)

    val process = builder.start()
    def stop(): Unit = {
      process.destroyForcibly()
      ()
    }
    // for when sbt or a person ends this JVM before the program has ended
    val hook =
      try sys.addShutdownHook(stop())
      catch { case e: IllegalStateException => stop(); throw e }
    try {
      if (!process.waitFor(LimitMinutes, TimeUnit.MINUTES))
        sys.error(s"the program did not end by itself:\n${Files.readString(output)}")
      Ended(process.exitValue, Files.readString(output))
    } finally {
      stop()
      // refused when this JVM is ending already
      Try(hook.remove())
      ()
    }
  }

  /** Makes the container's bot the one of the host `localhost`, and leaves the rest to the bot's
    * own `main`. Without it that bot would look for `https://localhost`, where there is nothing.
    *
    * @param args
    *   the port of the container, and then the bot's own
    */
  def main(args: Array[String]): Unit = {
    MwBot.fromSite(WikiContainer.localSite(args.head.toInt))
    MessageBot.main(args.tail)
  }
}
