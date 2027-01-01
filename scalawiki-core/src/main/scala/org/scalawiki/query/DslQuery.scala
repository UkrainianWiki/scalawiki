package org.scalawiki.query

import org.scalawiki.{MwBot, MwBotImpl}
import org.scalawiki.dto.cmd.Action
import org.scalawiki.dto.{MwException, PageList}
import org.scalawiki.json.Parser
import play.api.libs.json.{JsValue, Json}

import scala.concurrent.Future
import scala.util.{Failure, Success}

class DslQuery(
    val action: Action,
    val bot: MwBot,
    context: Map[String, String] = Map.empty
) {

  import scala.concurrent.ExecutionContext.Implicits.global

  var startTime: Long = 0

  def run(
      continue: Map[String, String] = Map("continue" -> ""),
      pages: PageList = new PageList(),
      limit: Option[Long] = None
  ): Future[PageList] = {

    val params = (action.pairs ++ continue).toMap

    if (startTime == 0)
      startTime = System.nanoTime()

    onProgress(pages.size)

    ask(params).transformWith {
      case Success(body) =>
        val parser = new Parser(action)
        parser.parse(body) match {
          case Success(newPages) =>
            pages.addPages(newPages)

            val newContinue = parser.continue
            if (newContinue.isEmpty || limit.exists(_ <= pages.size)) {

              onProgress(pages.size, done = true)
              Future.successful(pages)
            } else {
              run(newContinue, pages, limit)
            }

          case Failure(mwEx: MwException) =>
            failed(mwEx.copy(params = params))
          case Failure(ex) =>
            bot.log.error(s"${bot.host} exception $ex, body: $body")
            Future.failed(MwException(ex.getMessage, ex.getMessage, params))
        }

      case Failure(mwEx: MwException) => failed(mwEx)
      case Failure(ex)                => Future.failed(ex)
    }
  }

  /** The bot's answer as JSON. Only [[MwBotImpl]] has it without text; any other bot is asked with
    * `post`, as the trait's own `json` does, because a mock that stubs only `post` has no `json`.
    */
  private def ask(params: Map[String, String]): Future[JsValue] = bot match {
    case impl: MwBotImpl => impl.json(params)
    case other           => other.post(params).map(Json.parse)
  }

  private def failed(error: MwException): Future[PageList] = {
    if (error.expected) bot.log.warn(s"${bot.host} ${error.code}: ${error.info}")
    else bot.log.error(s"${bot.host} exception $error")
    Future.failed(error)
  }

  def onProgress(pages: Long, done: Boolean = false): Unit = {
    if (done) {
      val estimatedTime = (System.nanoTime() - startTime) / Math.pow(10, 9)

      bot.log.info(
        s"${bot.host} Action completed with $pages pages in $estimatedTime seconds,  $action.pairs"
      )
    } else {
      bot.log.info(s"${bot.host} pages: $pages action: $action.pairs")
    }
  }
}
