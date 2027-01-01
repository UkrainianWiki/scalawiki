# Phase 2: scalawiki-core over mediawiki4s Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `MwBot` keeps its API, while its HTTP, login, tokens, retries, write pacing and error decoding are done by mediawiki4s; Pekko, `http-extensions`, the retry library and the `http-cache/` request cache leave the build.

**Architecture:** `MwBotImpl` holds a `Wiki[Future]`. The Action DSL's parameter pairs go through `wiki.request`; the DSL's own Play JSON parser stays and learns MediaWiki's newer answer format (`formatversion=2`), the only one mediawiki4s asks for. Edits and uploads go through mediawiki4s's typed `Edit` and `Upload`. What can land before the swap (the parser, the replacements of Pekko's types, the end of the request cache) lands first, each proved by the existing tests, so that the swap itself is small.

**Tech Stack:** Scala 3.9.0, JDK 21, sbt 1.13.1, mediawiki4s (core, testkit) as an sbt source dependency, sttp client4 4.0.22 over `java.net.http`, play-json 3.0.6, SLF4J 2.0.16 with `slf4j-jdk-platform-logging`, specs2 5.11.0, MockServer 5.15.0.

**Spec:** `docs/superpowers/specs/2026-12-18-mediawiki4s-migration-design.md` ("Phase 2", "wlxjury's surface", "Acceptance check", "Performance check"), as amended by this plan's pull request ("Amendments to the design" below).

## Amendments to the design

1. **mediawiki4s comes from GitHub, not from a published jar, until its first release.** sbt builds it from a pinned commit (`ProjectRef` on the repository's URL). Tried on 2027-01-01 with this build: compile, a test with the test kit, `makePom` and the wlx fat jar work; about a minute with the clone. So phase 2 can start now, and the server's fat jar can be built. A *published* scalawiki still needs a *published* mediawiki4s: the POM would name a snapshot that exists nowhere. Task 1 makes the publish workflow refuse that.
2. **Dry run stays in scalawiki.** `DryRun` is switched on after bots may already exist, and `WikiConfig.dryRun` is fixed when a `Wiki` is made. `DryRun` is therefore asked at each write, as today, and writes the same files. It now also stops raw writes (`email`), which it misses today.
3. **`WriteWatcher` keeps its gate.** It is harmless next to mediawiki4s's own write slot, and removing it would only change what "in flight" means in the progress bar.

## Owner's decisions (2027-01-01)

- **Licence: the GPL is accepted for scalawiki.** scalawiki's source stays under Apache-2.0; a jar that contains or needs mediawiki4s (GPL-3.0-or-later) is distributed under the GPL's terms, and so is a program that uses it, wlxjury included. The README and the release notes say so.
- **Write interval: as now, no pause** (`writeInterval = 0`). The daily WLM run saves 479 pages (phase 1's dry runs), so each second of pause would add about 8 minutes. `SCALAWIKI_WRITE_INTERVAL` (seconds) sets one. What does change: mediawiki4s sends the writes of a wiki one at a time, where today two go out together.
- **No benchmarks yet.** Tasks 1–7 run no performance comparison; all of it is Task 8, started only when the owner says so.

## Global Constraints

- `master` takes changes through pull requests only, squash-merged; the agent never merges without the owner's approval of that pull request; every review thread gets a reply and is resolved.
- `scripts/check-private-strings.py` passes on every commit; no personal names, account names or local paths (`{work}/`, `{cache}/` placeholders).
- Tests and comparison runs are anonymous (`SCALAWIKI_LOGIN`, `SCALAWIKI_PASSWORD`, `MEDIAWIKI4S_*` credentials unset) and read-only (`--dry-run`). No test writes to a real wiki.
- A gap in mediawiki4s is a mediawiki4s pull request, never a workaround here.
- mediawiki4s is pinned to a full commit hash, in one place (`project/Dependencies.scala`), never to a branch.
- `ua.org.wikimedia.mediawiki4s` is imported only under `org.scalawiki.transport`, in `MwBot.scala`, `PageQueryImplDsl.scala` and test helpers, so that a changed package or coordinates of the first release touch few files.
- Kept by name and shape for wlxjury: `MwBot.fromHost(host, loginInfo = …)`, `MwBot.fromSite`, `MwBot.cache`, `bot.login(user, password): Future[String]`, `bot.post(Map): Future[String]`, `bot.run`, `bot.pageText`, `json.Parser`, the Action DSL, `DslQuery`, `SinglePageQuery`, `WithBot`, `spray.util.pimpFuture`.
- The request log lines stay `{host} GET url: …` and `{host} POST equivalent to: …` from `org.scalawiki.MwBotImpl`, one for each request a caller makes: `scripts/compare/summarize.py` counts them.
- At most 2 requests in flight per wiki (`maxConcurrent = 2`, today's pool).
- Nothing of `0.8.x` is deployed before the performance check on the final version (Task 8).

## Review Focus

1. **A flag that is present but `false`.** The old format leaves a false flag out, the new one may send `"emailable": false`. The parser asks `keys.contains("emailable")` and `contains("missing")` today, which would read every user as emailable. Every flag must be read by value. (Task 2)
2. **A login that fails.** mediawiki4s keeps the refused credentials and then asserts them on every request, so reads fail. Today a bot whose `login` answered other than `Success` goes on reading anonymously, and wlxjury relies on it. The wrapper must log out after a refused login. (Task 5)
3. **Logged in as an account without the bot right.** Reads must work, as today; only edits and uploads assert `bot`. Asserting `bot` on every request would break wlxjury's login. (Tasks 5 and 6)
4. **An API error in the body.** `post(Map)` returns `{"error": …}` as a string today. It must become a failed `Future` with an `MwException` of the same `code`, so that `transient`, `conflict` and `PageUpdater`'s retry keep working, also when mediawiki4s has wrapped the error in `RetriesExhausted` or `EditError`. (Task 5)
5. **Memory with large answers.** mediawiki4s parses a body into its own JSON tree, and the DSL parser needs Play's. Writing the tree back to text and parsing it again would hold three copies of a revision-content page. `DslQuery` must get the tree converted directly. (Task 5; measured in Task 8)

---

### Task 1: mediawiki4s from GitHub

**Files:**
- Modify: `project/Dependencies.scala`, `build.sbt`, `.github/workflows/ci.yml`, `.github/workflows/publish.yml`, `.scala-steward.conf` (only if Steward needs it), `README.md`
- Create: `scalawiki-core/src/main/scala/org/scalawiki/transport/WikiConfigs.scala`, `scalawiki-core/src/test/scala/org/scalawiki/transport/WikiConfigsSpec.scala`

**Interfaces:**
- Produces: `Dependencies.Mediawiki4sCommit: String`; in `build.sbt` `mediawiki4sCore` and `mediawiki4sTestkit` (`ProjectRef(uri(s"https://github.com/UkrainianWiki/mediawiki4s.git#$commit"), "core" | "testkit")`); core depends on them as `mediawiki4sCore, mediawiki4sTestkit % Test`.
- Produces: `object WikiConfigs { def forSite(site: Site, env: Map[String, String] = sys.env): WikiConfig }`, `private[scalawiki]`.

- [ ] **Step 1: Write the failing spec** `WikiConfigsSpec`:

```scala
"endpoint" in {
  WikiConfigs.forSite(Site.commons, Map.empty).endpoint.toString === "https://commons.wikimedia.org/w/api.php"
  WikiConfigs.forSite(Site.host("localhost", "http", Some(8080)), Map.empty).endpoint.toString ===
    "http://localhost:8080/w/api.php"
}
"concurrency, assertion and interval" in {
  val c = WikiConfigs.forSite(Site.commons, Map.empty)
  c.maxConcurrent === 2
  c.assertAs === AssertAs.User
  c.anonymousWrites === false
  c.writeInterval === 0.seconds
  WikiConfigs.forSite(Site.commons, Map("SCALAWIKI_WRITE_INTERVAL" -> "2")).writeInterval === 2.seconds
  WikiConfigs.forSite(Site.commons, Map("SCALAWIKI_WRITE_INTERVAL" -> "x")) must throwA[IllegalArgumentException]
}
"user agent" in {
  def ua(env: (String, String)*) = WikiConfigs.forSite(Site.commons, env.toMap).userAgent.value
  ua("SCALAWIKI_USER_AGENT" -> "A/1", "MEDIAWIKI4S_USER_AGENT" -> "B/1") === "A/1"
  ua("MEDIAWIKI4S_USER_AGENT" -> "B/1") === "B/1"
  ua() === "ScalaWiki/0.8 (https://github.com/UkrainianWiki/scalawiki)"
}
```

- [ ] **Step 2: Add the dependency** (the newest `main` commit of mediawiki4s whose CI is green) and run `sbt -batch "scalawiki-core/testOnly org.scalawiki.transport.WikiConfigsSpec"`. Expected: FAIL, `WikiConfigs` not found.
- [ ] **Step 3: Implement** `WikiConfigs.forSite`; the spec passes.
- [ ] **Step 4: CI.** Cache `~/.sbt/1.0/staging` with a key that holds `project/Dependencies.scala`'s hash. Check that `sbt test` at the root runs no mediawiki4s test (the aggregate lists scalawiki's projects only): the log names no `ua.org.wikimedia` suite.
- [ ] **Step 5: Publish guard.** In `publish.yml`, before "Test": `sbt -batch scalawiki-core/makePom`, then fail with `::error::scalawiki-core depends on an unpublished mediawiki4s` when the POM names a `mediawiki4s` version that contains `SNAPSHOT`. Run the same shell lines locally: they must fail now.
- [ ] **Step 6: README**: how the dependency is pinned, how to move the pin, how to try a local mediawiki4s (`publishLocal` there and a `-Dscalawiki.mediawiki4s={version}` switch in `build.sbt` that replaces the `ProjectRef`s by library dependencies), and the licence note (Owner's decisions).
- [ ] **Step 7: Whole suite**; expected 0 failed. Commit; pull request "build: mediawiki4s from a pinned GitHub commit".

### Task 2: the parser reads both answer formats

**Files:**
- Modify: `scalawiki-core/src/main/scala/org/scalawiki/json/{Parser,WikiReads,MwReads}.scala`
- Create: `scalawiki-core/src/test/scala/org/scalawiki/json/FormatVersion2Spec.scala`, fixtures in `scalawiki-core/src/test/resources/org/scalawiki/json/v2/`, `scalawiki-core/src/test/scala/org/scalawiki/json/FormatVersionLiveSpec.scala`

**Interfaces:**
- Produces: `Parser.parse(json: JsValue): Try[Seq[Page]]` beside `parse(str: String)`, which calls it.
- The existing specs, with the old format, stay unchanged and keep passing: both formats are read.

| Old (`formatversion=1`) | New (`formatversion=2`) |
|---|---|
| `query.pages` an object by page id | an array |
| text under `*` (revision, slot, langlink) | `content` (revision, slot), `title` (langlink) |
| flag present as `""` | `true`; may be present as `false` |
| `error: {code, info}` | `errors: [{code, text, module}]` with `errorformat=plaintext` |

- [ ] **Step 1: Write failing examples**, each with the old and the new answer and `parse(v1) === parse(v2)`: pages by title with one missing; revisions with content, without slots and with `slots.main`; imageinfo with metadata (a number, a string and a nested value); langlinks; links; categories; categoryinfo; `users` with `emailable: true`, `emailable: false` and absent, blocked, missing; `allusers`; `usercontribs`; `globaluserinfo` found and missing; a `continue` object; an `errors` answer giving `MwException("maxlag", …)`.
- [ ] **Step 2: Run** `sbt -batch "scalawiki-core/testOnly *FormatVersion2Spec"`. Expected: FAIL on every pair.
- [ ] **Step 3: Implement.** One `flag(name): Reads[Boolean]` for every flag: `""` and `true` are on; `false` and absent are off. Text: `content`, else `*`. `emailable` and `blocked` are read by value (Review Focus 1).
- [ ] **Step 4: Live check, off by default** (`-Dscalawiki.live=true`): `FormatVersionLiveSpec` asks uk.wikipedia and Commons anonymously for one small answer of each kind in both formats (at most 12 requests, one after another) and requires equal parses. Run it once by hand; its result goes in the pull request.
- [ ] **Step 5: Whole suite**; commit; pull request "json: read formatversion=2 as well".

### Task 3: our own types in place of Pekko's

**Files:**
- Create: `scalawiki-core/src/main/scala/org/scalawiki/util/FutureCache.scala` and its spec
- Modify: `MwBot.scala` (`cache`, `log`), `query/DslQuery.scala`, `query/PageQueryImplDsl.scala`, `util/WriteWatcher.scala`, `spray/util/pimps/PimpedFuture.scala`; wlx `Statistics.scala`; bots `stat/CatScan.scala`, `stat/ArticleStatBot.scala`; the specs that stub `log`

**Interfaces:**
- Produces: `final class FutureCache[K, V]` with what Pekko's `Cache` offered here and to wlxjury: `apply(key: K, genValue: () => Future[V])(implicit ec: ExecutionContext): Future[V]`, `get(key): Option[Future[V]]`, `put(key, value: Future[V])(implicit ec: ExecutionContext): Future[V]`, `remove(key): Unit`, `clear(): Unit`, `keys: Set[K]`, `size: Int`. Unbounded. `MwBot.cache: FutureCache[String, MwBot]`.
- Produces: `ActionBot.log: org.slf4j.Logger` (`MwBotImpl`'s is `LoggerFactory.getLogger(classOf[MwBotImpl])`); `WriteWatcher.enable(log: Logger = null)`.
- Produces: `PimpedFuture.await(implicit timeout: Duration = 1.minute)`, `ready` likewise.
- `QueryProgress` and its publication on Pekko's event stream go: nothing subscribes.

- [ ] **Step 1: Write the failing `FutureCacheSpec`**: two concurrent `apply` of one key run `genValue` once (hold the first with a `Promise`); a failed value is not kept, and the next `apply` runs again; a `genValue` that throws gives a failed future and is not kept; `put` then `get`; `keys` and `size`.
- [ ] **Step 2: Run it** (FAIL), **implement** on a `ConcurrentHashMap[K, Future[V]]` with a `Promise` put before `genValue` runs, **run it** (PASS).
- [ ] **Step 3: Switch the types.** `log.warning(m)` → `warn(m)`; `log.error(t, m)` → `error(m, t)`.
- [ ] **Step 4: Check** a small wlx dry run still writes its request lines to `logs/scalawiki.log` in the form `summarize.py` reads; run `python3 -I -m unittest discover -s scripts/compare -p 'test_*.py'`.
- [ ] **Step 5: Whole suite**; commit; pull request "core: SLF4J logger, FutureCache and Duration in place of Pekko's types".

### Task 4: the request cache goes

**Files:**
- Delete: `scalawiki-core/src/main/scala/org/scalawiki/cache/CachedBot.scala` and the specs in `src/test/scala/org/scalawiki/cache/`
- Modify: wlx `stat/Statistics.scala` (`imageQueryWiki`), `stat/cache/ImageDbProvider.scala` (`getImageQuery`), `query/ImageQuery.scala` (comment), test `WlmUaListsSpec.scala`; bots `stat/ArticleStatBot.scala`; `build.sbt` (scallop from core to wlx, which uses it only through core); `scripts/server/wlx-daily.sh` (the `http-cache` line), `RUNNING.md`, `CLAUDE.md`

- [ ] **Step 1: Write the failing spec** in `StatisticsCsvCacheSpec`'s style: an `ImageDbProvider` without an `imageQuery` uses the shared Commons bot (`MwBot.fromSite(Site.commons)`) and creates no `http-cache/` in the working folder.
- [ ] **Step 2: Implement:** each `new CachedBot(site, …)` becomes `MwBot.fromSite(site)` (two in wlx, one in `ArticleStatBot`, one in `WlmUaListsSpec`); `git grep CachedBot -- '*.scala'` is then empty.
- [ ] **Step 3: Check one run by hand:** an anonymous wlx dry run on a copy of the caches ends with status 0 and creates no `http-cache/`. The comparison of requests with the old jar is Task 8's.
- [ ] **Step 4: Whole suite**; commit; pull request "core: no http-cache request cache".

### Task 5: MwBot over mediawiki4s

**Files:**
- Create: `org/scalawiki/transport/{UjsonToPlay,WikiErrors}.scala` and their specs; `org/scalawiki/http/HttpClientSttp.scala`
- Modify: `MwBot.scala`, `LoginInfo.scala`, `http/HttpClient.scala`, `query/DslQuery.scala`; the bots `RedLinksBot`, `PartnersBot`, `VoteList`, `InstitutionList`, `UkWikiStat`, `CopyVio`
- Delete: `http/HttpClientPekko.scala`, test `util/TestHttpClient.scala`
- Modify tests: `util/{HttpStub,MockBotSpec}.scala`, `LoginSpec`, `MwBotSpec`, `PageQuerySpec`, `mockserver/*`, `CopyvioSpec`

**Interfaces:**
- Consumes: `WikiConfigs.forSite` (Task 1), `Parser.parse(JsValue)` (Task 2), `FutureCache`, `Logger` (Task 3).
- Produces: `class MwBotImpl(val site: Site, backend: Backend[Future] = MwBot.backend, configure: WikiConfig => WikiConfig = identity) extends MwBot`, with `private[scalawiki] val wiki: Wiki[Future]`. `MwBot.create/fromHost/fromSite` take `backend` where they took `http`.
- Produces: `MwBot.json(params: Map[String, String]): Future[JsValue]`, by default `post(params).map(Json.parse)`; `MwBotImpl` converts mediawiki4s's tree directly (Review Focus 5), and its `post` is `json(params).map(Json.stringify)`. `DslQuery` calls `json`.
- Produces: `UjsonToPlay(value: ujson.Value): JsValue`; `WikiErrors.toMwException(error: Throwable, params: Map[String, String]): Throwable`.
- Produces: `trait HttpClient { def get(url: String): Future[String]; def getBytes(url: String): Future[Array[Byte]] }`, `HttpClient.get(): HttpClient`. No Pekko type is left in it.
- Gone from `MwBot`: `system`; from `MwBotImpl`: `http`, `getToken`, `getTokens`, `parseResponse`, the `Uri` methods.

- [ ] **Step 1: `UjsonToPlaySpec`, then the code:** an object keeps its key order; `9007199254740991` stays a whole number without an exponent (`.as[Long]`); `1.5`, `true`, `null`, `""`, nested arrays; a 1,000-level nesting does not overflow the stack.
- [ ] **Step 2: `WikiErrorsSpec`, then the code:** `ApiError("maxlag", "x")` → `MwException("maxlag", "x")` with `transient`; `RetriesExhausted(10, ApiError("ratelimited", …))` → code `ratelimited`; `EditError.Conflict` with cause `ApiError("pagedeleted", …)` → `pagedeleted`, `conflict`; `EditError.ReadOnly` → `readonly`; `HttpError(503, _, html)` → code `503`, the text of the page's first `<code>` as info; `LoginFailed("Failed", …)` → `login-Failed`. Every `MwException` has the original as its cause; anything else comes back unchanged. The values of secret parameters (a name with `token` or `password`) are left out of `params`, since `MwException`'s message prints them.
- [ ] **Step 3: The test adapter.** `MockBotSpec.getBot(stubs*)` builds the bot over `ScriptedBackend.future(steps*)`, with `configure = _.copy(maxLag = None, writeInterval = 0.seconds, retry = RetryPolicy(maxAttempts = 2, initialDelay = 1.milli))`. `HttpStub(queryParam, response)` becomes a step that expects `queryParam - "format"` plus `format=json`, `formatversion=2`, `errorformat=plaintext`. The query specs keep their stubs and expectations; their old-format answers also show that the parser still reads them.
- [ ] **Step 4: Write the failing transport examples** in `MwBotSpec` and `LoginSpec`:
  - `post(Map)` is a POST, also for a short query; `get(Map)` a GET; each logs its one line; a secret parameter is `<redacted>` in the line;
  - an `errors` answer fails `post`, `get` and `run` with `MwException` of its code (Review Focus 4);
  - a raw `post` with a `token` parameter is a write (`write = true`): anonymous, it fails and nothing is sent; with `DryRun` on, nothing is sent;
  - `login` gives `Success`; a refused login gives the wiki's result code, **and the next read goes out without `assert`** (Review Focus 2); a 503 page gives `MwException` whose info holds "Error: 503, Service Unavailable";
  - after a login a read carries `assert=user`, never `bot` (Review Focus 3);
  - `MwBot.create` with refused credentials throws `login of … failed`;
  - `token` is the wallet's csrf token, asked for once;
  - `pageText` asks `{base}/index.php?title={Title}&action=raw`, `getByteArray` returns the bytes; both send the User-Agent.
- [ ] **Step 5: Run them** (FAIL), **implement, run them** (PASS). `LoginInfo.fromEnv` also reads `MEDIAWIKI4S_BOT_USER` and `MEDIAWIKI4S_BOT_PASSWORD` when its own two are unset; `scalawiki.anonymous` still wins. `scripts/compare/compare-runs.sh` (lines 62 and 241) also unsets these two, and the credential test of `test_compare_runs.py` sets them too and requires that no run sees them. `invalidateToken` does nothing (the session repairs a `badtoken`). `DslQuery` loses its retry (the pipeline retries an answer that is not JSON) and no longer sends `utf8`, `format`.
- [ ] **Step 6: MockServer specs** run through the real `java.net.http` backend, with the login as mediawiki4s does it (`meta=tokens&type=login`, `action=login`, the identity check); add one with a gzipped answer and one whose first answer is a 503 and second is good.
- [ ] **Step 7: A slow answer.** sttp's default read timeout is 1 minute; Pekko's here was 5. A MockServer answer delayed by 70 s, run once by hand, must succeed. If it does not, mediawiki4s gets a configurable timeout by a pull request there, and the pin moves.
- [ ] **Step 8: Live check by hand** (`-Dscalawiki.live=true`, anonymous): `WlmUaListsSpec` and `FormatVersionLiveSpec` pass.
- [ ] **Step 9: Whole suite.** Counts as before, less the deleted specs, plus the new ones; each deleted example is named in the pull request with what covers it now. Commit; pull request "core: MwBot over mediawiki4s". Edits still go through `post[T]` here, with their own parameters.

### Task 6: edits, uploads and email

**Files:**
- Modify: `query/PageQueryImplDsl.scala` (`edit`, `upload`), `ActionLibrary.scala`, `edit/PageUpdater.scala` (comments about Pekko's pool), `json/MwReads.scala` (readers nothing uses any more)
- Test: `EditSpec`, `edit/PageUpdaterSpec`, `util/DryRunSpec`; create `UploadSpec`, `EmailSpec`

**Interfaces:**
- Consumes: `MwBotImpl.wiki`, `WikiErrors` (Task 5).
- `SinglePageQuery.edit` and `upload` keep their signatures and still complete with `"Success"`. `multi` no longer changes anything; `token`, when given, is sent as it is.

- [ ] **Step 1: Write the failing examples:**
  - an edit sends `title`, `text`, `summary`, `section`, `bot`, `basetimestamp`, `baserevid`, `starttimestamp`, `assert=bot` and the session's token; by page id it sends `pageid`;
  - `editconflict`, `pagedeleted` and `articleexists` fail at once with an `MwException` whose `conflict` is true, and `PageUpdater` reads the page again and retries;
  - `badtoken` once: a fresh token is asked for and the edit succeeds, with the token asked for twice in all;
  - `maxlag` once, then success; `ratelimited` until the attempts end: `MwException("ratelimited", …)`;
  - an answer lost after the edit was sent (`Reply.fail(new java.net.SocketException("reset"))`): failed, and **not sent again**;
  - with `DryRun`: the file `dry-run/{host}/{title}.wiki` has the same bytes as today, nothing is sent, no token is asked for;
  - a `.png` upload has the part type `image/png`, one `assert=bot`, the given comment; a warning with `ignoreWarnings = false` fails with `MwException("upload-warning", …)` that names the warnings, where today the result `"Warning"` passed as success.
- [ ] **Step 2: Run** (FAIL), **implement** with `wiki.call(Edit(EditParams()…param("assert", "bot")))` and `wiki.call(Upload.file(…))`, a bot that is not an `MwBotImpl` (a mock) going through `post[T]`; **run** (PASS). The example "edit retry error once" goes: a result other than `Success` is an edit the wiki refused, and is reported.
- [ ] **Step 3: Write against a wiki on this computer.** Run the container of mediawiki4s's `docker/README.md`, log in with its generated bot password (never printed or saved), and by hand: edit, edit with a stale base (conflict), upload a PNG, `message`. Results, without any credential, go in the pull request.
- [ ] **Step 4: Whole suite**; commit; pull request "core: edits and uploads through mediawiki4s".

### Task 7: Pekko, http-extensions and retry leave

**Files:**
- Delete: `http-extensions/`, `scalawiki-core/src/main/resources/application.conf`
- Modify: `build.sbt`, `project/Dependencies.scala`, `.scala-steward.conf` (the Pekko pins), `.github/workflows/publish.yml` (three artifacts), wlx `Statistics.scala` (`MwBot.system.terminate()`), `logback.xml` (comments; `ua.org.wikimedia.mediawiki4s` at INFO), `README.md`, `RUNNING.md`, `CLAUDE.md`
- Create: `docs/migration/0.8.0-M2.md`

- [ ] **Step 1: Remove** them, and add `org.slf4j:slf4j-jdk-platform-logging:2.0.16`, so that mediawiki4s's warnings and retry notices (`System.Logger`) reach `logs/scalawiki.log`. Check with a MockServer 503 that the retry line is in the file.
- [ ] **Step 2: Check nothing is left** — `git grep -niE 'pekko|spraycookies|odelay|softwaremill.retry' -- ':!docs'` is empty but for history in comments; `sbt -batch "scalawiki-wlx/dependencyTree"` names none of them; the fat jar's size before and after goes in the pull request.
- [ ] **Step 3: The process ends by itself:** a wlx dry run on the caches exits with status 0 and no hanging threads; a bot's `main` (`RedLinksBot`) returns.
- [ ] **Step 4: Release notes**, the source and behaviour changes for users:
  - `bot.post(Map)` and `get(Map)` return the **new format** (`formatversion=2`): `query.pages` is an array, flags are `true`, text is under `content`. Code that reads the body itself must change. wlxjury has such code: one check reads `pages` as an object and would silently find no missing pages;
  - an API error fails the `Future` with `MwException`; it is no longer a body to inspect;
  - `MwBot.system`, `HttpClientPekko`, `CachedBot`, `QueryProgress` and the artifact `http-extensions` are gone; `bot.log` is an SLF4J logger; `pimpFuture`'s `await` takes a `Duration`, so an implicit Pekko `Timeout` in scope is no longer picked up;
  - anonymous writes fail before anything is sent; writes go out one at a time, without a pause unless `SCALAWIKI_WRITE_INTERVAL` sets one; the licence note.
- [ ] **Step 5: wlxjury.** On the draft Scala 3 branch's code, in a throwaway local branch that is never pushed, compile against this build (`publishLocal` of both projects, removed afterwards) and run its import specs (`services.imports`). Every error and failure is explained by a line of the release notes, or fixed here.
- [ ] **Step 6: Whole suite**; commit; pull request "build: Pekko, http-extensions and retry removed".

### Task 8: the check on the final version

**Not started until the owner says so** ("Do not benchmark yet"). The rerun the owner asked to have on the final version: it covers phase 1's open points too.

- [ ] **Step 1: Ask the owner for a quiet window.** The known cost is about an hour for resync; fresh is "hours of requests" (`docs/migration/perf/phase-0.md`).
- [ ] **Step 2: Comparison A, the server before and after** — the `0.7.0` jar on JDK 17 against the new jar on JDK 21: `cached`, `resync`, `fresh`, `wle`, with `--cache-removed`, on copies of the server's caches. Expected: the same dry-run text and caches, except for edits made between the runs, the fresh ukwiki files and #758's known changes of scores. To keep #758 apart, the old jar is `0.7.0` with #758 applied, built locally.
- [ ] **Step 3: Comparison B, what causes the resync memory** — the same old jar on JDK 21 against the new jar on JDK 21, `resync` only.
- [ ] **Step 4: Judge** by the design's budgets (time +10 %, memory +5 %, requests no more than before plus the cache hits). Resync at `-Xmx1g` is the critical one: it reached 1001 MB in phase 1. Anything over budget is explained or fixed before deployment; raising the server's heap is the owner's decision.
- [ ] **Step 5: Write** `docs/migration/perf/phase-2.md`; pull request "Phase 2 check".

## After the plan (the owner's)

- A scalawiki tag needs mediawiki4s's first release; then the `ProjectRef`s become library dependencies and the publish guard passes. The server's jar does not wait for it.
- Deployment: JDK 21 on the server, the new jar, `SCALAWIKI_USER_AGENT`; then a week of comparing the daily runs, the publishing phase in particular (dry runs do not show write pacing).
- Issues to close with the release: #2, #3, #43, #44, #47, #49, #52.
