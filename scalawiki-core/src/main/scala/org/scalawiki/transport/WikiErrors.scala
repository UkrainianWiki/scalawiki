package org.scalawiki.transport

import org.jsoup.Jsoup
import org.scalawiki.dto.MwException
import ua.org.wikimedia.mediawiki4s.modules.EditError
import ua.org.wikimedia.mediawiki4s._

import scala.annotation.tailrec

/** mediawiki4s's errors as scalawiki's [[MwException]]. */
private[scalawiki] object WikiErrors {

  /** The [[MwException]] of an error the wiki gave, with the wiki's code and text, also when
    * mediawiki4s has wrapped it, and the error itself as the cause. Anything else (a lost
    * connection, an answer that is not JSON, a write without a login) comes back unchanged.
    *
    * @param params
    *   the parameters of the request; the values of secret ones are not kept, since the message of
    *   an [[MwException]] prints them
    */
  def toMwException(error: Throwable, params: Map[String, String]): Throwable =
    codeAndInfo(error).fold(error) { case (code, info) =>
      val exception = MwException(code, info, Secrets.redacted(params))
      exception.initCause(error)
      exception
    }

  @tailrec
  private def codeAndInfo(error: Throwable): Option[(String, String)] = error match {
    case ApiError(EditFailure.Code, _, _, edit, _) =>
      Some(EditFailure.Code -> EditFailure.info(UjsonToPlay(edit)))
    case e: ApiError               => Some(e.code -> e.info)
    case e: HttpError              => Some(e.status.toString -> explanation(e.body))
    case LoginFailed(result, why)  => Some(s"login-$result" -> why.getOrElse(""))
    case RetriesExhausted(_, last) => codeAndInfo(last)
    case e: ModuleError            =>
      e.getCause match {
        case null  => ofKind(e).map(_ -> e.getMessage)
        case cause => codeAndInfo(cause)
      }
    case _ => None
  }

  /** The code of an edit error that does not say which answer of the wiki it comes from. */
  private def ofKind(error: ModuleError): Option[String] = error match {
    case _: EditError.Conflict      => Some("editconflict")
    case _: EditError.AlreadyExists => Some("articleexists")
    case _: EditError.Missing       => Some("missingtitle")
    case _: EditError.RateLimited   => Some("ratelimited")
    case _: EditError.ReadOnly      => Some("readonly")
    case _                          => None
  }

  /** What an error page says: the text of its first `code` element, else the whole body. */
  private def explanation(body: String): String =
    Option(Jsoup.parse(body).selectFirst("code")).fold(body)(_.text())
}
