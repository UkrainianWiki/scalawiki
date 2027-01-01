package org.scalawiki.query

import java.time.ZonedDateTime

import org.scalawiki.dto.Page

import scala.concurrent.Future

trait SinglePageQuery {

  def whatTranscludesHere(
      namespaces: Set[Int] = Set.empty,
      continueParam: Option[(String, String)] = None
  ): Future[Iterable[Page]]

  def categoryMembers(
      namespaces: Set[Int] = Set.empty,
      continueParam: Option[(String, String)] = None
  ): Future[Iterable[Page]]

  /** @param limit
    *   value for the `rvlimit` API parameter, or `None` to omit it entirely.
    *   `Some("max")` (the default) walks the whole revision history; `None`
    *   asks MediaWiki for the current revision only.
    */
  def revisions(
      namespaces: Set[Int] = Set.empty,
      props: Set[String] = Set.empty,
      continueParam: Option[(String, String)] = None,
      limit: Option[String] = Some("max")
  ): Future[Iterable[Page]]

  def revisionsByGenerator(
      generator: String,
      generatorPrefix: String,
      namespaces: Set[Int] = Set.empty,
      props: Set[String] = Set.empty,
      continueParam: Option[(String, String)] = None,
      limit: String = "max",
      titlePrefix: Option[String] = None
  ): Future[Iterable[Page]]

  def imageInfoByGenerator(
      generator: String,
      generatorPrefix: String,
      namespaces: Set[Int] = Set(),
      props: Set[String] =
        Set("timestamp", "user", "size", "url" /*, "extmetadata"*/ ),
      continueParam: Option[(String, String)] = None,
      limit: String = "max",
      titlePrefix: Option[String] = None
  ): Future[Iterable[Page]]

  def edit(
      text: String,
      summary: Option[String] = None,
      section: Option[String] = None,
      token: Option[String] = None,
      multi: Boolean = false,
      basetimestamp: Option[ZonedDateTime] = None,
      baseRevId: Option[Long] = None,
      startTimestamp: Option[ZonedDateTime] = None
  ): Future[Any] // TODO specific result

  /** Uploads a local file as the page.
    *
    * @param filename
    *   the path of the file; it is read when the turn of this write comes, which may be long after
    *   the call, so the file must stay unchanged until the future completes
    * @param ignoreWarnings
    *   publishes the file in spite of the wiki's warnings, over one of the same name too; without
    *   it an upload with warnings fails
    */
  def upload(
      filename: String,
      text: Option[String] = None,
      comment: Option[String] = None,
      ignoreWarnings: Boolean = false
  ): Future[String]

  def withContext(context: Map[String, String]): SinglePageQuery
}
