package org.scalawiki.dto

case class MwException(
    code: String,
    info: String,
    params: Map[String, String] = Map.empty
) extends RuntimeException(
      s"MediaWiki Error: code: $code, info: $info, params: $params"
    ) {

  /** The page is not the one that was read. The same edit would be refused again, so the caller
    * must read the page again and make the edit anew, as `org.scalawiki.edit.PageUpdater` does.
    */
  def conflict: Boolean = MwException.conflictCodes.contains(code)

  /** The wiki was busy or read-only, or refused a token, and would take the same request at another
    * time. The bot has already sent it again, with pauses, as often as it may: there is nothing
    * left for the caller to repeat at once.
    */
  def transient: Boolean = MwException.transientCodes.contains(code)

  /** Not a fault of the program: the log has one line for it and no stack trace. */
  def expected: Boolean = conflict || transient

  /** The code and the text in one line for the log; the text may be a whole error page. */
  private[scalawiki] def line: String = {
    val text = info.trim.replaceAll("\\s+", " ")
    val shown = if (text.length <= MwException.LineLength) text
    else text.take(MwException.LineLength) + "…"
    s"$code: $shown"
  }
}

object MwException {

  private val LineLength = 300

  /** API `error.code` values that mean another edit landed between our read and
    * our write (`editconflict`), the page was deleted (`pagedeleted`), or it was
    * created by someone else while we prepared a create (`articleexists`).
    * See [[MwException.conflict]]. */
  val conflictCodes: Set[String] =
    Set("editconflict", "pagedeleted", "articleexists")

  /** The codes of [[MwException.transient]]: the API's own, and an HTTP status.
    *   - `maxlag`      — the wiki's databases lag behind
    *   - `ratelimited` — the account or the address asked too often
    *   - `429`         — the same, as an HTTP status
    *   - `readonly`    — the wiki is in read-only mode
    *   - `badtoken`    — the wiki refused the token, and a new one of the session too */
  val transientCodes: Set[String] =
    Set("maxlag", "ratelimited", "429", "readonly", "badtoken")

  /** The codes of [[MwException.expected]]. */
  val expectedCodes: Set[String] = conflictCodes ++ transientCodes
}
