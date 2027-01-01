package org.scalawiki.query

import java.nio.file.{Files, Paths}

import org.scalawiki.{MwBot, MwBotImpl}
import java.time.ZonedDateTime

import org.scalawiki.dto.cmd._
import org.scalawiki.dto.cmd.edit._
import org.scalawiki.dto.cmd.query._
import org.scalawiki.dto.cmd.query.list._
import org.scalawiki.dto.cmd.query.prop._
import org.scalawiki.dto.cmd.query.prop.rvprop.RvProp
import org.scalawiki.dto.{MwException, Namespace, Page}
import org.scalawiki.json.MwReads._
import org.scalawiki.transport.EditFailure
import org.scalawiki.util.{DryRun, WriteWatcher}
import ua.org.wikimedia.mediawiki4s.api.ParamValue
import ua.org.wikimedia.mediawiki4s.id.{PageId => WikiPageId, RevisionId}
import ua.org.wikimedia.mediawiki4s.model.{EditResult, UploadResult, UploadWarning}
import ua.org.wikimedia.mediawiki4s.modules.{Edit => WikiEdit, EditParams, Upload, UploadParams}
import ua.org.wikimedia.mediawiki4s.title.{FileName, PageRef, PageTitle}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, blocking}

class PageQueryImplDsl(
    query: Either[Set[Long], Set[String]],
    bot: MwBot,
    context: Map[String, String] = Map.empty
) extends PageQuery
    with SinglePageQuery {
  import PageQueryImplDsl._

  override def withContext(context: Map[String, String]): PageQueryImplDsl =
    new PageQueryImplDsl(query, bot, context)

  override def revisions(
      namespaces: Set[Int],
      props: Set[String],
      continueParam: Option[(String, String)],
      limit: Option[String]
  ): Future[Iterable[Page]] = {

    import org.scalawiki.dto.cmd.query.prop.rvprop._

    val pages = query.fold(
      ids => PageIdsParam(ids.toSeq),
      titles => TitlesParam(titles.toSeq)
    )

    // `limit == None` means "current revision only": omit `rvlimit` (MediaWiki
    // then returns just the latest revision and no `rvcontinue`) and cap
    // DslQuery at the number of pages asked for, so it cannot page backwards
    // through the whole history with content even if a continuation appears.
    val revisionParams: Seq[RvParam] =
      RvProp(RvPropArgs.byNames(props.toSeq)*) +: limit.map(RvLimit(_)).toSeq

    val action = Action(
      Query(
        pages,
        Prop(Info(), Revisions(revisionParams*))
      )
    )

    val runLimit =
      if (limit.isEmpty) Some(query.fold(_.size, _.size).toLong) else None

    bot.run(action, context, runLimit)
  }

  override def revisionsByGenerator(
      generator: String,
      generatorPrefix: String,
      namespaces: Set[Int],
      props: Set[String],
      continueParam: Option[(String, String)],
      limit: String,
      titlePrefix: Option[String]
  ): Future[Iterable[Page]] = {

    val pageId: Option[Long] = query.left.toOption.map(_.head)
    val title: Option[String] = query.right.toOption.map(_.head)

    val generatorArg =
      ListArgs.toDsl(generator, title, pageId, namespaces, Some(limit))
    val queryParams = pagesParam(pageId, title, generatorArg) ++ Seq(
      Prop(
        Info(),
        Revisions(RvProp(RvPropArgs.byNames(props.toSeq)*))
      ),
      Generator(
        ListArgs.toDsl(generator, title, pageId, namespaces, Some(limit)).get
      )
    )

    val action = Action(Query(queryParams*))
    bot.run(action, context)
  }

  override def imageInfoByGenerator(
      generator: String,
      generatorPrefix: String,
      namespaces: Set[Int],
      props: Set[String],
      continueParam: Option[(String, String)],
      limit: String,
      titlePrefix: Option[String]
  ): Future[Iterable[Page]] = {
    import org.scalawiki.dto.cmd.query.prop.iiprop._

    val pageId: Option[Long] = query.left.toOption.map(_.head)
    val title: Option[String] = query.right.toOption.map(_.head)

    val generatorArg =
      ListArgs.toDsl(generator, title, pageId, namespaces, Some(limit))
    val queryParams = pagesParam(pageId, title, generatorArg) ++ Seq(
      Prop(
        ImageInfo(
          IiProp(IiPropArgs.byNames(props.toSeq)*)
        )
      ),
      Generator(generatorArg.get)
    )

    val action = Action(Query(queryParams*))
    bot.run(action, context)
  }

  private def pagesParam(
      pageId: Option[Long],
      title: Option[String],
      generatorArg: Option[GeneratorArg]
  ) = {
    val pagesInGenerator = generatorArg.exists(
      _.pairs
        .map(_._1)
        .exists(p => p.endsWith("title") || p.endsWith("pageid"))
    )
    if (pagesInGenerator) Seq.empty[QueryParam[String]]
    else {
      title.map(t => TitlesParam(Seq(t))).toSeq ++ pageId
        .map(id => PageIdsParam(Seq(id)))
        .toSeq
    }
  }

  /** Saves the page and completes with `"Success"`, also when nothing changed. An edit the wiki
    * refuses fails with its [[MwException]].
    *
    * An edit whose outcome is unknown (a lost or late answer, an error page) fails and is not sent
    * again: it may be saved. What is sent again is only what mediawiki4s repeats for a write: an
    * edit that the wiki refused because it is busy, one that never left, and one with a token of
    * the session that is no longer good.
    *
    * @param token
    *   sent as it is; by default the session gives its own
    * @param multi
    *   changes nothing
    */
  override def edit(
      text: String,
      summary: Option[String] = None,
      section: Option[String] = None,
      token: Option[String] = None,
      multi: Boolean = false,
      basetimestamp: Option[ZonedDateTime] = None,
      baseRevId: Option[Long] = None,
      startTimestamp: Option[ZonedDateTime] = None
  ): Future[String] = {

    val page = query.fold(
      ids => PageId(ids.head),
      titles => Title(titles.head)
    )

    // `basetimestamp` / `baserevid` make MediaWiki reject the edit with an
    // `editconflict` error if the page's current revision has moved past the one
    // we read, instead of silently clobbering the intervening edit;
    // `starttimestamp` catches the page being deleted meanwhile (`pagedeleted`).
    def typed(own: MwBotImpl): Future[String] = {
      val target: PageRef[PageTitle] = query.fold(
        ids => PageRef.Id(WikiPageId(ids.head)),
        titles => PageRef.page(PageTitle(titles.head))
      )
      val optional = Seq[Option[EditParams => EditParams]](
        summary.map(s => _.summary(s)),
        section.map(s => _.section(s)),
        basetimestamp.map(t => _.basetimestamp(t.toInstant)),
        baseRevId.map(id => _.baserevid(RevisionId(id))),
        startTimestamp.map(t => _.starttimestamp(t.toInstant)),
        token.map(t => _.token(t))
      ).flatten
      val required = EditParams(target).text(text).bot().param("assert", AssertBot)
      val params = optional.foldLeft(required)((params, set) => set(params))

      // the text is left out: an error would print all of it
      val shown = Map("action" -> "edit") ++ page.pairs ++
        summary.map("summary" -> _) ++ section.map("section" -> _)
      own.write(WikiEdit(params), shown) {
        case _: EditResult.Saved | _: EditResult.Unchanged | _: EditResult.DryRun => Succeeded
      }
    }

    def posted(other: MwBot): Future[String] = {
      val optional: Seq[EditParam[Any]] =
        basetimestamp.map(BaseTimestamp(_)).toSeq ++
          baseRevId.map(BaseRevId(_)) ++
          startTimestamp.map(StartTimestamp(_)) ++
          section.map(Section(_)) ++
          summary.map(Summary(_))
      val params = Action(Edit(Seq[EditParam[Any]](page, Text(text)) ++ optional*)).pairs.toMap ++
        Map("bot" -> "x", "assert" -> "bot", "token" -> token.getOrElse(other.token))

      other
        .post(editReads, params)
        .map { edit =>
          if ((edit \ "result").asOpt[String].contains(Succeeded)) Succeeded
          else throw MwException(EditFailure.Code, EditFailure.info(edit))
        }
        .recoverWith {
          // for the next edits; this one is not repeated
          case e: MwException if e.code == "badtoken" && token.isEmpty =>
            other.invalidateToken()
            Future.failed(e)
        }
    }

    def publish(): Future[String] = {
      bot.log.info(s"Request ${bot.host} edit page: $page, summary: $summary")
      val saved = bot match {
        case own: MwBotImpl => typed(own)
        case other          => posted(other)
      }
      saved.map { s =>
        bot.log.info(s"Response ${bot.host} edit page: $page: $s")
        s
      }
    }

    def save(): Future[String] = Future {
      val title = query.fold(ids => s"pageid-${ids.head}", _.head)
      val file = DryRun.saveEdit(bot.host, title, text)
      bot.log.info(s"Dry run: not publishing ${bot.host} edit page: $page, saved to $file")
      Succeeded
    }

    // An edit that lost a race is the caller's to rebuild from the page as it is now (see
    // PageUpdater), so it is not counted as a dropped write.
    val isConflict: Throwable => Boolean = {
      case e: MwException => e.conflict
      case _              => false
    }
    write(s"edit ${bot.host} / $page", isConflict)(() => publish())(() => save())
  }

  /** Uploads the local file and completes with `"Success"`. It is sent again only as an [[edit]]
    * is. The file is read when the turn of this write comes, which may be long after the call, so
    * it must stay unchanged until the future completes. Warnings of the wiki, unless they are
    * ignored, fail it with an [[MwException]] of the code `upload-warning` that names them: the
    * file is not published then.
    */
  override def upload(
      filename: String,
      text: Option[String] = None,
      comment: Option[String] = None,
      ignoreWarnings: Boolean = false
  ): Future[String] = {
    val page = query.toOption.fold(filename)(_.head)
    val sentComment = comment.getOrElse("update")
    val shown = Map("action" -> "upload", "filename" -> page, "comment" -> sentComment)

    def warned(warnings: String) = MwException("upload-warning", warnings, shown)

    def typed(own: MwBotImpl): Future[String] =
      Future(blocking(Files.readAllBytes(Paths.get(filename)))).flatMap { bytes =>
        val params = UploadParams()
          .filename(FileName(page))
          .comment(sentComment)
          .ignorewarnings(ignoreWarnings)
          .param("assert", AssertBot)
        val call = Upload.file(
          text.fold(params)(params.text),
          bytes,
          Upload.contentType(filename)
        )
        own.write(call, shown) {
          case UploadResult.Warnings(warnings, _) =>
            throw warned(warnings.map(describe).mkString("; "))
          case _: UploadResult.Uploaded | _: UploadResult.DryRun => Succeeded
        }
      }

    def posted(other: MwBot): Future[String] = {
      val params = shown ++ Map("assert" -> "bot", "token" -> other.token) ++
        text.map("text" -> _) ++
        (if (ignoreWarnings) Seq("ignorewarnings" -> "true") else Seq.empty)
      other.postFile(uploadResponseReads, params, "file", filename).map { result =>
        if (result == Succeeded) result
        else throw warned(s"action=upload answered result=$result")
      }
    }

    def publish(): Future[String] = bot match {
      case own: MwBotImpl => typed(own)
      case other          => posted(other)
    }

    def skip(): Future[String] = Future {
      DryRun.skipUpload()
      bot.log.info(s"Dry run: not uploading $filename to ${bot.host} as $page")
      Succeeded
    }

    write(s"upload ${bot.host} / $page")(() => publish())(() => skip())
  }

  /** Hands a write to [[WriteWatcher]]. Many callers (contest report generators) fire edits and
    * discard the future: when the CLI has enabled it, the watcher throttles the writes, logs their
    * failures instead of losing them, and lets the process wait for every write before it exits.
    *
    * In a dry run `hold` runs in place of `send`, also when the dry run began while the write was
    * waiting.
    */
  private def write(desc: String, benign: Throwable => Boolean = _ => false)(
      send: () => Future[String]
  )(hold: () => Future[String]): Future[String] = {
    val dryRun = DryRun.isEnabled
    WriteWatcher.submit(if (dryRun) s"dry-run $desc" else desc, benign)(() =>
      if (dryRun || DryRun.isEnabled) hold() else send()
    )
  }

  private def describe(warning: UploadWarning): String = warning match {
    case UploadWarning.Exists(file)           => s"exists: ${file.value}"
    case UploadWarning.Duplicate(files)       => s"duplicate: ${files.map(_.value).mkString(", ")}"
    case UploadWarning.DuplicateArchive(file) => s"duplicate-archive: ${file.value}"
    case UploadWarning.WasDeleted(file)       => s"was-deleted: ${file.value}"
    case UploadWarning.BadFilename(file)      => s"badfilename: ${file.value}"
    case UploadWarning.NoChange               => "nochange"
    case UploadWarning.Other(code, detail)    => s"$code: $detail"
  }

  override def whatTranscludesHere(
      namespaces: Set[Int],
      continueParam: Option[(String, String)]
  ): Future[Iterable[Page]] = {
    val pages = query.fold(
      ids => EiPageId(ids.head),
      titles => EiTitle(titles.head)
    )

    val action = Action(
      Query(
        ListParam(
          EmbeddedIn(
            pages,
            EiLimit("max"),
            EiNamespace(namespaces.toSeq)
          )
        )
      )
    )

    bot.run(action, context)
  }

  override def categoryMembers(
      namespaces: Set[Int],
      continueParam: Option[(String, String)]
  ): Future[Iterable[Page]] = {
    val pages = query.fold(
      ids => CmPageId(ids.head),
      titles => CmTitle(titles.head)
    )

    val cmTypes = namespaces
      .filter(_ == Namespace.CATEGORY)
      .map(_ => CmTypeSubCat) ++
      namespaces.filter(_ == Namespace.FILE).map(_ => CmTypeFile)

    val cmParams = Seq(
      pages,
      CmLimit("max"),
      CmNamespace(namespaces.toSeq)
    ) ++ (if (cmTypes.nonEmpty)
            Seq(CmType(cmTypes.toSeq*))
          else
            Seq.empty)

    val action = Action(
      Query(
        ListParam(
          CategoryMembers(cmParams*)
        )
      )
    )

    bot.run(action, context)
  }
}

private object PageQueryImplDsl {

  /** What an edit or an upload that is saved completes with. */
  val Succeeded = "Success"

  /** Refuses a write of an account without the bot right. */
  val AssertBot: ParamValue = ParamValue.Single("bot")
}
