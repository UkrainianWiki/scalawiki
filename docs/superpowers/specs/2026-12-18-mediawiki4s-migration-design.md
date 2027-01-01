# scalawiki on mediawiki4s: migration design

Date: 2026-12-18. Status: draft for the owner's review.

## Intent

scalawiki is the project's old MediaWiki client (Scala 2.13, Pekko HTTP, Play JSON, `Future`).
mediawiki4s is its successor (Scala 3.9, sttp4, typed request classes generated from `paraminfo`,
typed response bindings). This design moves scalawiki onto mediawiki4s in this repository
(`UkrainianWiki/scalawiki`), without a new repository, in phases that each leave the daily
Wiki Loves X statistics run working.

Why:

1. **Keep scalawiki's API alive as a wrapper** over mediawiki4s, for its users. One is real:
   wlxjury (Scala 2.13, Play 3) imports `org.scalawiki` in 62 files and depends on
   `scalawiki-core` and `scalawiki-wlx`.
2. **Prove mediawiki4s against real use.** wlx, the one application run daily, exercises the
   typed bindings it needs; every gap found is fixed in mediawiki4s, not worked around here.
3. **Fix scalawiki's long-standing issues** by replacing the layer that causes them (see
   "Issues closed").
4. **Move the bots, wlx first, to mediawiki4s directly**, and wlx's command line from scallop to
   decline.

## Goals

- A last Scala 2.13 release of scalawiki that wlxjury freezes on.
- Scala 3.9 and JDK 21 for every module after it.
- scalawiki-core's `MwBot` API kept, its HTTP, login, retry and error handling done by mediawiki4s.
- wlx's queries and writes on mediawiki4s's typed bindings, on `Future`.
- wlx's options on decline, with the same option names.
- The daily and weekly server runs never broken, and never slower or hungrier; each phase is
  checked by comparing its dry-run output, run time and memory with the previous phase's.

## Non-goals

- No cross-build. Scala 2.12 is already gone (master builds 2.13 only). wlxjury freezes on the
  last 2.13 release and moves to Scala 3 on its own schedule, then takes a Scala 3 release. A
  Scala 2.13 build cannot consume mediawiki4s (union types, named tuples, inline).
- No response cache. wlx's own CSV caches (per-year images, all-time images, deleted images,
  monument lists, with incremental sync by revision) do the real work; `CachedBot` and
  `http-cache/` are dropped, not ported.
- No direct style (ox) yet: wlx stays on `Future`. ox may come later (see "Next steps").
- The `streams` (Pekko actor rewrite) and `fory` (serialization) branches were experiments: they
  are parked as branches, not ported, not merged.
- A full typed translation of scalawiki's Action DSL into mediawiki4s's generated classes and
  bindings. The wrapper swaps the transport only (see "Approaches").
- Porting the bots other than wlx onto bindings. They all stay (some may be revived), migrated to
  Scala 3 and running on the wrapper; a bot that is revived is ported then.

## Anti-goals

- A daily stats run that publishes different galleries or numbers than before without a known
  reason.
- Workarounds in scalawiki for what mediawiki4s lacks. A gap is a mediawiki4s pull request.
- Account names, personal paths or credentials in code, config, tests or docs (#734's rules).
- Breaking wlxjury's frozen build: a published scalawiki version is never moved or deleted.

## Approaches

### The wrapper (step 4 of the owner's plan)

- **A. Transport swap (chosen).** `MwBot` keeps its methods. `get`/`post(Map)` send the DSL's
  existing parameter pairs through mediawiki4s's `Wiki[Future]` raw tier (`wiki.request` of an
  `ApiRequest`) and hand back the body; Play JSON parsing of the DSL's responses stays. Edit and
  upload in `SinglePageQuery` go through mediawiki4s's typed `Edit` and `Upload`. About 0.5–1k
  lines. Removes Pekko HTTP, `http-extensions`, the retry library and the two-step login, and
  brings `maxlag`, retries of outright refusals, write pacing, token repair and error decoding.
- B. Full typed wrapper: translate every DSL class to generated params and every response through
  the bindings into `Page`/`Image`. About 3.5k lines, hard to keep faithful (scalawiki flattens
  every result into `Page`), and mostly a test of the wrapper, not of mediawiki4s. Rejected.
- C. No wrapper: freeze scalawiki-core on 2.13. Rejected: drops goals 1 and 3.

The coverage check (why 2) is done by wlx's port onto typed bindings (phase 3), which uses
exactly what wlx needs, rather than by the wrapper.

### wlxjury during the move

- **Freeze on a last 2.13 release (chosen by the owner).** wlxjury pins to it and moves to
  Scala 3 later.
- Cross-build 2.13 and 3 through phase 1: buys time only until phase 2. Rejected.
- wlxjury to Scala 3 first: makes scalawiki wait. Rejected.

### wlx's concurrency style

- **Stay on `Future` (chosen by the owner, for the least change first).** `Wiki[Future]` with
  core's `futureRuntime`; pagers read with `all`/`foldLeft` (or a Pekko `Source` where streaming
  helps). The `ImageQuery` and `MonumentQuery` traits keep their `Future` signatures, so
  `Statistics`, the reports and the specs that fake those traits stay as they are.
- Direct style on ox (`Wiki[Identity]`, `par`, `pager.flow`): the style of mediawiki4s's own bots.
  Deferred, possibly later.

## Constraints

- `master` takes changes through pull requests only, squash-merged; an agent never merges without
  the owner's approval of that pull request; every review thread is answered and resolved
  (mediawiki4s's rules, applied here).
- **Releases** follow wlxjury's plan (`docs/plans/2026-11-03-ci-and-scalawiki-packages.md` in
  wlxjury): versions from plain tags without `v` (`0.7.0-M1`, `0.7.0`) through sbt-dynver
  (`dynverVTagPrefix := false`); a publish workflow on tag push checks that the version is exactly
  the tag and not a snapshot, runs the tests and publishes to GitHub Packages with `GITHUB_TOKEN`;
  no snapshots are published; a published version is never moved or deleted; the root aggregate
  and `scalawiki-bots` are not published.
- **mediawiki4s is released before a scalawiki that depends on it is published.** Amended
  2027-01-01: until that release, phase 2 is built and deployed (the fat jar) on a pinned commit of
  mediawiki4s's GitHub repository, as an sbt source dependency. A published scalawiki cannot depend
  on a git commit, so its tags wait for mediawiki4s's first release, through mediawiki4s's release
  process (`docs/releasing.md` there; the owner's steps).
- The server (wlm.org.ua) runs `scripts/server/wlx-daily.sh` daily and `wlx-resync.sh` weekly
  from the fat jar, today built from the `daily-server-run` branch. It needs JDK 21 installed
  before phase 1 is deployed. Its `secrets.env` holds `SCALAWIKI_LOGIN`/`SCALAWIKI_PASSWORD`
  (a bot password) and may hold `SCALAWIKI_USER_AGENT`. wlxjury runs on the same server, on
  Java 17.
- Wikimedia API etiquette: serial requests. Today `application.conf` caps Pekko's pool at 2
  connections; mediawiki4s's `WikiConfig.maxConcurrent` defaults to 1 and paces writes by
  `writeInterval`.
- **Dates (proposed, the owner's to confirm):** phases 2 and 3 are deployed before the WLE season
  (May 2027); nothing is deployed during a contest's upload month or the weeks its daily reports
  are watched (WLE in May, WLM in September and October).

## Phases

Each phase is one or more pull requests, gets its own implementation plan, and ends with the
acceptance check below. A phase is deployed to the server before the next one starts.

### Phase 0: housekeeping and the last 2.13 release

1. Merge #733 (stable gallery order; already running on `daily-server-run`) and #734 (no account
   names or personal paths; moves the User-Agent contact to `SCALAWIKI_USER_AGENT`), each after
   the owner approves it. After #733 the server jar is built from `master`; the branch `daily-server-run`
   is kept (plans, docs and history refer to it), and the daily server job is unchanged. #734 needs the server's environment updated as its description says.
2. Merge #728 as it is (Java 17 baseline, anonymous tests, live specs off by default, `sbt-bintray`
   and dead resolvers gone): the last 2.13 release must run on wlxjury's Java 17.
3. The publishing change of wlxjury's plan: sbt-dynver, `publishTo` GitHub Packages, the publish
   workflow, `publish / skip` for the root and `scalawiki-bots`, `pomIncludeRepository := false`.
   `http-extensions` is published, since `scalawiki-core`'s POM depends on it.
4. Tag the last 2.13 release (`0.7.0`, after a `0.7.0-M1` if wlxjury wants to try it first) and
   pin wlxjury to it (a wlxjury pull request). `0.7.x` stays the 2.13 line: a fix wlxjury needs
   before its own move to Scala 3 is a `0.7.x` tag from a `0.7.x` branch.
5. Close with a comment, branches kept: #678 (its commits are already on master), #652 (DuckDB,
   an experiment), #393 (SQL dumps, conflicting since 2023).
6. Close the Scala Steward pull requests (about 37) with a note: phase 1 replaces most of those
   dependencies. Steward resumes on the Scala 3 build.
7. `fory` and `streams` stay parked. The local checkout is already on `master`; `fory` holds two
   commits that are not on `origin/fory`: "improvements" (2026-05-19) and the May `CLAUDE.md`
   draft with three CSV-cache plans. "improvements" carries a personal User-Agent contact and an
   account name, so before `fory` is pushed those are removed from it. It also has two fixes that
   `master` lacks: an HTML "You are making too many requests" body read as `ratelimited` and
   retried (3 tries, 5 s apart), and Pekko's `max-response-reason-length = 512`. They are
   cherry-picked to `master` only if the daily run meets those failures before phase 2, which
   replaces both.

### Phase 1: JDK 21 and Scala 3.9, no behaviour change

`-release:21`, CI on JDK 21 only, the `initialize` guard asking for 21. Scala 3.9.0 for every
module, the bots included, no cross-build. Version line `0.8.x`. Known work (from the Scala 3
readiness survey of 2026-12-24; plan: `docs/superpowers/plans/2026-12-24-phase-1-jdk21-and-scala-3.9.md`):

- sbt 1.10.6 → 1.13.1: Scala 3.8 and later need sbt 1.11.5 or newer.
- Play JSON 2.9 (`com.typesafe.play`) → `org.playframework` play-json 3.0.6 (same packages).
- ficus → Typesafe Config read directly. A `ficus_3` exists, but it is built on Scala 3.1.1 and
  its `ArbitraryTypeReader` (which `MessageBot` uses) is empty.
- chronoscala, the one library with no Scala 3 artifact, is used only in two specs but is a
  compile dependency of `scalawiki-core`: `java.time` instead, and the dependency removed.
- Twirl 1.5 → `org.playframework.twirl` 2.0.9, plugin and API (`finance/SecretaryBot`).
- scala-chart → JFreeChart 1.0.19 declared directly: no source imports scala-chart; wlx already
  uses the JFreeChart it brings.
- specs2 4 → specs2 5.11.0 (built on Scala 3.9). specs2-mock has no Scala 3 artifact in any line,
  so the 7 specs that mix it in (21 mocks of `MwBot`, `MonumentQuery`, `ImageQuery`) move to
  mockito-scala 2.2.5 (published for 2.13 and 3, on mockito-core; its `IdiomaticMockito` keeps the
  `returns` stubs; not its specs2 module, which needs specs2 4), on 2.13 first; specs2 5 also drops `must_==` (148 uses, `===` instead), `MatchResult` and
  `NoLanguageFeatures`. specs2 4.x is published for Scala 3 too; 5 is chosen as the maintained line.
- Errors on Scala 3: procedure syntax (10 `main` methods in the bots) and `do … while` (2). Unicode
  arrows, `JavaConverters` and the deprecated `mapValues` only warn on 3.9; they are rewritten
  anyway, `mapValues` as `.view.mapValues` (still lazy).
- `Manifest` in `Cmd.byType` still compiles on 3.9 (deprecated) and has no callers; `WithBot` is an
  implicit value, not a conversion; `CookieJar`'s conversions are private; `pimpFuture` compiles
  unchanged and stays an `implicit def` (wlxjury imports it by name).
- Every other library has a Scala 3 artifact at the version in use (better-files, retry,
  scala-csv, scallop, Pekko, scalacheck, scala-xml); the POI converters and xwiki blame are Java.
  Pekko stays at 1.0.3 / Pekko HTTP 1.0.1 (wlxjury pins its Pekko to scalawiki's).
- The jar's path changes (`target/scala-3.9.0/`): `run-stats.*`, the profiling scripts and the
  docs name it; the server scripts take the jar from `SW_JAR` and need no change.

Everything valid on Scala 2.13 lands on 2.13 first, so the switch pull request holds only what
needs the new compiler; a 2.13 `-Xsource:3` compile is used once, locally, as a check. The
phase's check runs the `0.7.0` jar on JDK 17 against the new jar on JDK 21 (the server before and
after), with a JDK-21-only measurement first to tell the JDK's share from Scala 3's.

The public API keeps its names and shapes, so that wlxjury's move to Scala 3 needs only its own
syntax fixes (see "wlxjury's surface").

### Phase 2: scalawiki-core over mediawiki4s (transport swap)

Plan, with its amendments to this section:
`docs/superpowers/plans/2027-01-01-phase-2-core-over-mediawiki4s.md`. `MwBotImpl` holds a `Wiki[Future]` built
from the site's endpoint and a `WikiConfig`:

- `get`/`post(Map)` → `wiki.request(ApiRequest(...))`, the body returned as today's `String`.
  `post` keeps a request posted. The pipeline adds `format=json`, `formatversion=2` and
  `errorformat=plaintext`; the DSL's parsers must read `formatversion=2` (or the request asks for
  what the parsers expect): which one is the builder's call, checked against the fixtures.
- `login`: `LoginInfo.fromEnv()` → `Credentials.BotPassword`, read from `SCALAWIKI_LOGIN` and
  `SCALAWIKI_PASSWORD`, and also from `MEDIAWIKI4S_BOT_USER`/`_PASSWORD`; `login(user, password)`
  keeps working (a bot password). A bot built with `loginInfo = None` stays anonymous.
  `SCALAWIKI_USER_AGENT` → the `WikiConfig` User-Agent, else `MEDIAWIKI4S_USER_AGENT`.
- `token`/`invalidateToken` → the session's wallet; callers that pass a token stop needing one.
- `SinglePageQuery.edit` → the `Edit` binding (`bot`, the base timestamp and revision kept);
  `upload` → `Upload` (fixes the duplicate `assert` key and the hard-coded `image/jpeg`).
- `DryRun` → `WikiConfig.dryRun` with an `onDryRun` that writes `dry-run/<host>/<title>.wiki`
  exactly as today, so the acceptance check keeps working.
- `pageText` (index.php `action=raw`) and `getByteArray(url)` are not API calls: plain sttp GETs on
  the same backend and User-Agent.
- `WriteWatcher` keeps its quiescence role (waiting for the reports' background writes); its
  concurrency gate may go, since the `Wiki` paces writes. `AsyncGate` stays.
- `CachedBot` and `Cache` are removed; wlx's two uses (`Statistics.scala` for ukwiki,
  `ImageDbProvider.getImageQuery` for Commons) become live bots. Consequence: the list of contest
  files hosted on ukwiki is fetched fresh each run, where today the server's 14-day expiry of
  `http-cache/` can leave it two weeks stale. `MwBot.cache` (the per-domain bot memo wlxjury
  uses) is a different thing and stays.
- Removed: Pekko HTTP, `http-extensions`, the retry library, `MwBot.system` and the global bot
  memo's blocking; `log: LoggingAdapter` becomes an SLF4J logger. Pekko leaves the build unless
  something outside the HTTP layer still needs it.
- Core's MockServer and `TestHttpClient` specs keep checking the HTTP level through the new
  transport, moved to mediawiki4s-testkit's `ScriptedBackend` where they faked `HttpClient`.
- The bots run on this wrapper unchanged.

### Phase 3: wlx on typed bindings, and decline

wlx stops calling the DSL and `MwBot` and uses `Wiki[Future]` bindings directly, behind its
unchanged `ImageQuery` and `MonumentQuery` traits, mapping rows to scalawiki's `Image`, `Page`
and `Revision` at that boundary (the WLX logic in `Image` and Sweble template parsing stay in
scalawiki). This covers all of wlx: `Statistics` and its reports, and the other entry points
(`ListUpdater`, `ListFileNSRemover`, `RatingListFiller` and `--fill-lists-rating`,
`KatotthMonumentListCreator`, `SubsetCreator`, `Checker`, `CampaignList`).

| wlx need | mediawiki4s |
|---|---|
| contest files by category or file template | `wiki.query.generator(CategoryMembers(…) / EmbeddedIn(…)).prop(Info()).prop(Revisions(ids ++ content ++ timestamp ++ user ++ userid)).prop(ImageInfo(timestamp ++ user ++ size ++ metadata ++ mediatype)).pages` |
| cheap sweeps (id + latest revision) | the same generators with `Revisions(ids ++ timestamp)` |
| files by page id in batches | `wiki.query.pageIds(…)` (the engine splits by the multi-value limit) |
| deleted-file check | `pageIds` read for `Missing` |
| category sizes | `CategoryInfo` |
| original uploader | `ImageInfo.history(title, user)` |
| author renames | `Users.byNames`, `Revisions` content of `User talk:` |
| monument lists | `EmbeddedIn` generator with `Revisions` content (ns 0 and 4) |
| a list as of a date | `Revisions.historyById` with `rvstart` |
| report pages | `Edit` with `bot` (`wiki.pages.save` cannot set `bot` yet: a mediawiki4s PR adds it) |
| list rewrites (`PageUpdater`) | `wiki.pages.edit` (conflicts read again and retried) |
| charts | `Upload` |

Every need the bindings lack becomes a mediawiki4s pull request and release first (generated
inputs and hand-written code in separate pull requests, as its rules say), then the wlx change.

The public signatures wlxjury uses from wlx (`MonumentQuery`, `CampaignList`, the wlx DTOs) keep
their shapes; what changes is how they are implemented. Where a signature takes an `MwBot`
(`WithBot`), it keeps an overload that does.

`StatParams` and `RateConfig` move from scallop to decline (`com.monovore::decline`), with the
same option names, defaults, `--verbose` pre-scan and `--resync-only` validation, so the server
scripts do not change. The bots' one scallop user (`PageGenerators` with `Replace`) and
`CachedBot.main` (gone in phase 2) leave too, so scallop leaves the build. Exit statuses and
Ctrl-C handling may use mediawiki4s-cli's `cli` package (`ExitStatus`, `StopSignal`) where it
fits; that is the builder's call.

CSV moves from scala-csv to FastCSV (`de.siegmar:fastcsv`, the version wlxjury uses, 4.4.1),
as wlxjury has done, so the two share one CSV library. Its users are wlx's cache files and
exports (`ImageCsvImporter`, `ImageCsvExporter`, `MonumentCsvExporter`, `MonumentDbCache`,
`DeletedImagesCsv`, `Katotth`, `DesnaRegionSpecialNomination`) and the bots' `CsvComparator`.
The cache files on the server are read as they are: before the switch, a spec reads every file
of a copy of the server's `csv-cache/` with both libraries and requires the same rows, and
writing those rows back with FastCSV gives the same bytes (quoting, separators, line endings,
encoding); a difference is settled in FastCSV's settings, never by rewriting the caches.
scala-csv then leaves the build. mediawiki4s itself has no CSV code and takes none.

FastCSV is chosen partly for speed, and wlx reads large cache files (the all-images file of WLM
UA is the largest), so the switch is measured on its own, as a commit of its own with nothing
else in it: the performance check's cached scenario (whose time is mostly reading the caches)
on the jar before and after that commit, and a read benchmark of every file of the server's
`csv-cache/` copy with each library (wall time, the median of three runs after a warm-up, and
peak heap; one JVM per library and file, the same `-Xmx1g` as the server). The results go in
`docs/migration/perf/phase-3.md`, the benchmark's script with them. The switch is kept only when
neither number is worse than the performance check's budget (time +10 %, memory +5 %); a gain is
recorded, not required.

Specs that use canned API JSON (`ImageQueryApiSpec`, `CampaignListSpec`,
`AuthorsContributedSpec`) are rewritten on `ScriptedBackend` with sanitised fixtures;
`WlmUaListsSpec`, the one live spec, stays off by default. The entry points that write
(`ListUpdater`, `KatotthMonumentListCreator`, the list fills) are checked by scripted specs and by
a dry run each.

### Phase 4: bots

All bots stay, on Scala 3 (phase 1) and on the wrapper (phase 2). A bot that is revived is ported
to mediawiki4s's bindings like wlx, in a phase of its own.

## wlxjury's surface

The parts of scalawiki wlxjury uses, which phases 1–3 keep by name and shape (wlxjury's own move
to Scala 3 adapts only its syntax): `MwBot.fromHost(host, loginInfo = …)`, `MwBot.cache`,
`bot.login(user, password)`, the Action DSL (`dto.cmd`), `json.Parser`, `MonumentQuery`,
`CampaignList` and `WithBot`, and the wlx DTOs; also (found by the phase 1 survey in wlxjury's 65
files that import scalawiki) `spray.util.pimpFuture` (`.await`), `http.HttpClient`, `query.DslQuery`
and `query.SinglePageQuery`, `wikitext.TemplateParser`, `wlx.ImageDB`, `wlx.CountryParser`,
`wlx.stat.ContestStat` and `wlx.dto.SpecialNomination`. The list is taken from wlxjury's imports at the
start of phase 1 and checked again at the end of each phase by compiling wlxjury's uses against
the new build (a scratch branch of wlxjury on Scala 3, not merged).

## Acceptance check (every phase)

Run by the agent, locally, anonymously and read-only (proposed; the owner's to confirm):

1. The owner provides a copy of the server's `csv-cache/` (images and monuments); it is copied
   into two scratch folders.
2. The previous phase's jar and the new jar run back to back, each on its own copy, with
   `--dry-run --dry-run-dir {dir}`: the WLM Ukraine daily command, the weekly `--resync-only`
   command, and a WLE Ukraine run (`-c wle-ua`).
3. `diff -r` of the two dry-run folders and the two `csv-cache/` copies. Expected differences only:
   - phase 2 onwards, the ukwiki-hosted files (fresh instead of up to 14 days stale);
   - edits made on the wikis between the two runs.

   Any other difference is explained before the phase is deployed.
4. The owner deploys (JDK 21 before phase 1, `secrets.env` changes) and watches the first real
   daily run (its publish summary and log).

`--images-from-csv` is not used for this: it switches the monument cache off and so turns the
monument lists into a full live fetch.

## Performance check (every phase)

wlx is tuned for run time and memory, both on a fresh run (no `csv-cache/`: every year fetched
and parsed) and on a cached run (the daily case: CSVs read, the current year synced). Each phase
shows it made neither worse, in the same session as the acceptance check, on the same machine:

- **Scenarios:**
  - **cached**: the WLM Ukraine daily command on a copy of the server's `csv-cache/` and of its
    `http-cache/` (`CachedBot`'s request cache, pruned at 14 days), each run on its own copies,
    three runs per jar, the median compared;
  - **cached resync**: the weekly `--resync-only` command, once per jar;
  - **fresh**: the daily command with an empty `csv-cache/` (all years from 2012), once per jar,
    the two jars one after the other, never at once (API etiquette).
- **JVM options as on the server:** `-Xmx1g -XX:+ExitOnOutOfMemoryError
  -XX:+UseStringDeduplication` and the headless and encoding flags of `run-stats.sh`. A run that
  fails with `OutOfMemoryError` under them fails the check.
- **Measured per run:** wall time (`/usr/bin/time -v`, which also gives the process's maximum
  RSS); wlx's own `Memory:` line (heap peak, max after GC, GC count and time, process peak RSS);
  the time of each progress phase (`Progress.phase`/`phaseF`: fetching monument lists, fetching
  images, generating reports, publishing); and the number of API requests per wiki. The new build
  logs every API request as today's does, so the counts compare.
- **Budgets (proposed, the owner's to confirm):** max after GC and process peak RSS (the maximum
  RSS `/usr/bin/time -v` measures; wlx's own reading is shown beside it) no more than 5 % above
  the previous phase; wall time and each phase's time no more than 10 % above (live wikis add
  noise, hence the median of three for the cached run); a difference under 1 s or 10 MB is never
  over budget, whatever its percentage; no more API requests than
  before, except the known extra ones (from phase 2, the ukwiki file list fetched each run). A
  request the old jar answered from `http-cache/` (a `cached {host} POST` line, counted apart)
  is a request once phase 2 removes that cache, so from phase 2 the budget is the old jar's
  requests plus its cache hits. A
  run over budget is explained or fixed before the phase is deployed.
- **Reported** as one table per phase (old, new, change) in the phase's pull request.
- **Dry runs send no writes,** so write pacing is not in these numbers: after deployment the
  first week of real daily runs is compared with the week before from the server's logs (run
  time and the `Memory:` line), the publishing phase in particular.

Two rules keep the numbers:

- **Rows are folded as they arrive.** wlx maps each page or row of a mediawiki4s pager to its
  `Image` or monument (slim for past years, through the shared `ValuePool`) inside
  `foldLeft`/streaming, and never collects a year's raw rows first (`pager.all` only for small
  reads). A raw row with revision content and image metadata is many times the size of its slim
  `Image`.
- **The wrapper and the bindings are configured to today's request pattern:** reads with at most
  the concurrency of today's pool (`application.conf`: 2 connections per host;
  `WikiConfig.maxConcurrent`), and a `writeInterval` chosen so that publishing takes no longer
  than today unless the owner accepts slower, politer writes (mediawiki4s's default
  `writeInterval` is 10 s, which alone adds about 10 s per published page). `maxlag` waits are real-run time
  and show up only in the post-deployment comparison.

## Issues closed along the way

Phase 2: #2 (MediaWiki error responses), #3 (swallowed exceptions), #52 (error handling),
#43/#44 (hangs, Pekko's max-open-requests), #47 (edits saved too often: write pacing and
`maxlag`), #49 (response caching: closed as not needed). Phase 3: #236 (another command-line
parser; decline instead), #18 (`paraminfo` parser: mediawiki4s's generator), #11 and #41 (the
query DSL and Play JSON, for wlx). The rest are reviewed in phase 0 and closed or kept.

## Left to the builder

- The order of the Scala 3 fixes inside phase 1 (a 2.13 `-Xsource:3` pass first, or not).
- Whether the DSL's parsers move to `formatversion=2` or the transport asks for the old format.
- Whether `WriteWatcher`'s gate goes in phase 2.
- Whether `0.7.0-M1` precedes `0.7.0` (wlxjury's preference).

## Next steps (not planned)

- wlx in direct style on ox, in two stages (query layer, then orchestration).
- wlxjury on Scala 3 and the `0.8.x` line.
- `scalawiki-dumps` producing mediawiki4s's shared model records (`mediawiki4s-model`), as the
  mediawiki4s design's addendum on other sources describes.
- Deprecating scalawiki-core's DSL once nothing in this repository or wlxjury uses it.
- A home for wlx: here, or under mediawiki4s's `bots/`.
