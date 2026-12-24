# Phase 1: JDK 21 and Scala 3.9 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** scalawiki builds and runs on JDK 21 with Scala 3.9.0 for every module (no cross-build), version line `0.8.x`, with the same behaviour as `0.7.0`: wlx's dry-run output and caches unchanged, its time and memory within the design's budgets.

**Architecture:** Everything that is valid Scala 2.13 lands on 2.13 first, in small pull requests each proved by the unchanged test suite (and, where wlx output could move, by a dry-run comparison with the `0.7.0` jar). The switch pull request then holds only what needs the Scala 3 compiler. The phase ends with the design's acceptance and performance check, old jar on JDK 17 against new jar on JDK 21 (the server before and after), and the `0.8.0-M1` tag.

**Tech Stack:** Scala 2.13.15 → 3.9.0, sbt 1.10.6 → 1.13.1, JDK 17 → 21, specs2 4.20.9 → 5.11.0, play-json (`org.playframework`) 3.0.6, Twirl (`org.playframework.twirl`) 2.0.9, JFreeChart 1.0.19; the comparison tool `scripts/compare/` (Python 3, bash).

**Spec:** `docs/superpowers/specs/2026-12-18-mediawiki4s-migration-design.md` (sections "Phase 1", "wlxjury's surface", "Acceptance check", "Performance check"). Facts: `{survey}` = the Scala 3 readiness survey of 2026-12-24 (kept outside the repository; its findings that change the design are folded into the design by this plan's pull request).

## Global Constraints

- `master` takes changes through pull requests only, squash-merged; the agent never merges without the owner's approval of that pull request; every review thread gets a reply and is resolved.
- `scripts/check-private-strings.py` passes on every commit; no personal names, account names or local paths in files or commit messages (`{work}/`, `{cache}/` placeholders).
- Tests and comparison runs are anonymous (`SCALAWIKI_LOGIN`/`SCALAWIKI_PASSWORD` unset) and read-only (`--dry-run`).
- The public API keeps its names and shapes (design, "wlxjury's surface"), including `spray.util.pimpFuture` as an `implicit def`, `WithBot`, `MwBot.cache` (Pekko HTTP caching), the Action DSL, `SpecialNomination.fromConfig(config: Config): Seq[SpecialNomination]`.
- Pekko stays at 1.0.3 and Pekko HTTP at 1.0.1 (wlxjury pins its Pekko to scalawiki's).
- `-release:21` / `--release 21`; the `initialize` guard asks for 21; CI on JDK 21 only.
- Scala 3.9.0 for every module, bots included; no `crossScalaVersions`.
- No published snapshot; the owner tags `0.8.0-M1`; a published version is never moved.
- The `0.7.x` branch is the 2.13 line and is not touched by this plan.
- Behaviour-preserving rewrites only: a deprecated `m.mapValues(f)` becomes `m.view.mapValues(f)` (still lazy), never a strict `map`.

## Review Focus

1. **`SpecialNomination.fromConfig` without ficus** (published, used by wlxjury and every daily run): a missing optional key must still read as `None`/`Nil`, a present empty list as `Nil`, an unknown `mediaType` must still fail with the same message, a config without `nominations` must still give `Seq.empty`. Task 3 pins these in a spec on the ficus version first.
2. **A JDK-only regression hidden in the compiler switch:** time or memory moving because of JDK 21 (GC defaults, string deduplication) must be seen apart from Scala 3's effect. Task 1 measures JDK 21 alone (same 2.13 jar, JDK 17 vs 21); Task 7 measures the whole phase.
3. **play-json 3's readers changing what wlx parses** (numbers as strings, missing fields, `JsLookup` defaults) in the monument and image pipelines: Task 2's dry-run comparison against the `0.7.0` jar must show no differences in `dry-run/` and `csv-cache/`.
4. **A verification that checks less after the library swap:** each `there was one(q).m(arg)` / `there was no(q).m(...)` in `StatisticsCsvCacheSpec` must become a `was called` / `wasNever called` with the same arguments, and a failing one must still fail its example (mockito-scala throws rather than returning a specs2 result), so a spec that passed for the right reason still does. Task 4 counts them before and after (18 + 1 raw `verify`).
5. **Laziness changed by a syntax rewrite:** `mapValues`/`filterKeys` rewritten into strict collections would change evaluation order and memory on wlx's large maps (`ImageDB`). Task 5 uses only `.view.mapValues`/`.view.filterKeys` and the performance check (Task 7) covers memory.

---

### Task 1: JDK 21

**Files:**
- Modify: `build.sbt` (`scalacOptions`/`javacOptions` `-release:17` → 21, lines 54-55; guard `VersionNumber("17")` → `"21"` and its message, lines 63-75), `project/CompatibleJavaVersion.scala` (comment only, if it names 17)
- Modify: `.github/workflows/ci.yml` (matrix `java: [17, 21]` → `[21]`), `.github/workflows/publish.yml` (`java-version: 17` → 21), `.github/workflows/scala-steward.yml` (17 → 21)
- Modify: `run-stats.sh` (Java check 17 → 21, lines 15, 41-45 and header comments), `run-stats.ps1` (`-lt 17` → 21, comment)
- Modify: `scripts/compare/compare-runs.sh`, `scripts/compare/test_compare_runs.py` (per-side JDK)
- Modify: `README.md`, `RUNNING.md`, `CLAUDE.md` (Java 17 → 21 where they state the requirement; the Releases table is Task 7's)

**Interfaces:**
- Produces: `compare-runs.sh --old-java {home} --new-java {home}`: each run of that side gets `JAVA_HOME={home}` (unset when not given: `java` from `PATH`, as today); a `{home}` without an executable `bin/java` exits 2 before any run, since `run-stats.sh` would otherwise fall back to `PATH`'s `java` and measure the wrong JDK. `compare-runs.sh --old-run-stats {file}`: the old side's runs (warm-up included) get `{file}` as their `run-stats.sh` (default the repository's, as today; the test hook `COMPARE_RUN_STATS_OVERRIDE` still wins for both sides), because this task raises the repository launcher's minimum to 21 and the old side runs on 17. Task 7 uses both.

- [ ] **Step 1: Write the failing tests** in `test_compare_runs.py`: `test_per_side_java_home`: the fake `run-stats.sh` writes `${JAVA_HOME:-none}` to `java-home.txt`; with `--old-java {tmp}/jdk-old --new-java {tmp}/jdk-new` (each with an executable `bin/java`) every `cached/old-*` run holds `{tmp}/jdk-old` and every `new-*` run `{tmp}/jdk-new`; without the options both hold `none`; a `--old-java` path that is not a directory, or a directory without an executable `bin/java`, exits 2 before any run. `test_old_side_launcher`: with `--old-run-stats {file}` the old runs hold `{file}`'s content as `run-stats.sh` and the new runs the repository's; a `{file}` that is not a regular file exits 2 before any run.
- [ ] **Step 2: Run it** — `python3 -I -m unittest discover -s scripts/compare -p 'test_*.py'`. Expected: FAIL (unknown option).
- [ ] **Step 3: Implement** the three options in `compare-runs.sh` (argument parsing, the checks with exit 2, `JAVA_HOME` in `run_one`'s `env` for that side, the old side's launcher; the warm-up runs use their side's JDK and launcher too) and document them in the script header and RUNNING.md's comparison section.
- [ ] **Step 4: Run the tests.** Expected: all pass.
- [ ] **Step 5: Change the JDK** in the files listed above.
- [ ] **Step 6: Verify the guard** — `JAVA_HOME={jdk17} sbt -batch about` fails with the guard's message naming 21; `sbt -batch about` on JDK 21 succeeds.
- [ ] **Step 7: Run the whole suite on JDK 21** — `env -u SCALAWIKI_LOGIN -u SCALAWIKI_PASSWORD sbt -batch test > {work}/test-task1.log 2>&1; s=$?; tail -20 {work}/test-task1.log; echo "sbt exit $s"`. Expected: passed counts as in the 0.7.0 publish run (832 passed, 20 skipped, 4 pending), 0 failed.
- [ ] **Step 8: JDK-only measurement** (Review Focus 2) — build `scalawiki-wlx/assembly` at the `0.7.0` tag (once, kept as `{work}/jars/0.7.0.jar` with its sha256) and its launcher (`git show 0.7.0:run-stats.sh > {work}/run-stats-0.7.0.sh`), and run `compare-runs.sh --old {work}/jars/0.7.0.jar --old-run-stats {work}/run-stats-0.7.0.sh --new {work}/jars/0.7.0.jar --old-java {jdk17} --new-java {jdk21} --cache {copy of csv-cache} --http-cache {copy of http-cache} --scenarios cached,wle --out {work}/task1-out`. Expected: no differences in `dry-run/` or `csv-cache/`; the table goes into the pull request as "JDK 21 alone" (budgets apply; an over-budget metric is explained before merging).
- [ ] **Step 9: Commit and open the pull request** "JDK 21: build, CI and run-stats on 21; compare-runs per-side JDK".

### Task 2: Build-only swaps on 2.13 (sbt, play-json, JFreeChart, Twirl)

**Files:**
- Modify: `project/build.properties` (`sbt.version=1.13.1`, mediawiki4s's)
- Modify: `project/plugins.sbt` (`com.typesafe.sbt:sbt-twirl:1.5.1` → `org.playframework.twirl:sbt-twirl:2.0.9`)
- Modify: `project/Dependencies.scala`, `build.sbt`: play-json `com.typesafe.play` 2.9.4 → `org.playframework` %% `play-json` 3.0.6; twirl-api → `org.playframework.twirl` %% `twirl-api` 2.0.9; wlx's `de.sciss %% scala-chart` → `org.jfree % jfreechart % 1.0.19`; remove the unused `H2V`, the malformed `log4j:log4j-core`/`log4j-api` overrides, the `isScala213` setting and the `isScala213` parameters of `Library.Play.*`
- Modify: `.scala-steward.conf` (drop the ignores of the old Twirl groups)
- Modify: `scalawiki-bots/src/main/twirl/org/scalawiki/bots/resolution.scala.html` only if Twirl 2 refuses it

- [ ] **Step 1: Make the changes**; `sbt -batch compile Test/compile`. Expected: success (play-json 3 keeps the package `play.api.libs.json`; JFreeChart 1.0.19 is the version scala-chart brought, so `ChartUtilities` stays).
- [ ] **Step 2: Run the whole suite.** Expected: 0 failed, counts as in Task 1.
- [ ] **Step 3: Check the published POM** — `sbt -batch scalawiki-core/makePom scalawiki-wlx/makePom`; the POMs name `org.playframework` play-json 3.0.6, no `com.typesafe.play`, no `scala-chart`, no repositories.
- [ ] **Step 4: Dry-run comparison** (Review Focus 3) — the Task 2 jar against `{work}/jars/0.7.0.jar`, both on JDK 21, `--scenarios cached,wle` with the cache copies and an empty `--out {work}/task{N}-out` of this task's own. Expected: no differences in `dry-run/` or `csv-cache/`, within budget; any difference is explained or fixed before the pull request.
- [ ] **Step 5: Commit and open the pull request** "build: sbt 1.13.1, play-json 3 (org.playframework), Twirl 2, JFreeChart directly".

### Task 3: ficus and chronoscala out

**Files:**
- Create: `scalawiki-core/src/main/scala/org/scalawiki/util/ConfigReads.scala`
- Create: `scalawiki-core/src/test/scala/org/scalawiki/util/ConfigReadsSpec.scala`
- Create: `scalawiki-wlx/src/test/scala/org/scalawiki/wlx/dto/SpecialNominationConfigSpec.scala`
- Modify: `scalawiki-wlx/src/main/scala/org/scalawiki/wlx/dto/SpecialNomination.scala` (lines 6, 69-103)
- Modify: `scalawiki-bots/.../museum/Entry.scala` (lines 9, 223-235), `MessageBot.scala` (6-7, 37-49), `stat/Event.scala` (20-28), `museum/Pereiaslav.scala`, `scalawiki-bots/src/test/.../museum/EntrySpec.scala` (4, 146-150)
- Delete: `scalawiki-core/src/test/scala/org/scalawiki/time/DateTimeReadersSpec.scala` (it tests ficus's reader; its cases move to `ConfigReadsSpec`)
- Modify: `scalawiki-core/src/test/.../RevisionFilterSpec.scala`, `scalawiki-dumps/src/test/.../XmlParserSpec.scala` (chronoscala → `java.time`)
- Modify: `build.sbt` (remove `ficus` and `chronoscala` from core's dependencies, lines 112-113; from bots' if listed), `project/Dependencies.scala`

**Interfaces:**
- Produces (`org.scalawiki.util.ConfigReads`, an object of plain functions over `com.typesafe.config.Config`):
  - `optString(c: Config, path: String): Option[String]`
  - `optStrings(c: Config, path: String): Option[Seq[String]]`
  - `optInts(c: Config, path: String): Option[Seq[Int]]`
  - `zonedDateTime(c: Config, path: String): ZonedDateTime` (parses with `ZonedDateTime.parse`; a number or an unparsable string throws `DateTimeParseException`, as ficus's reader did)
  - `optLocalDate(c: Config, path: String): Option[LocalDate]`
  - `configs(c: Config, path: String): Seq[Config]`
  
  Each `opt…` is `None` when the path is missing or `null` (ficus's `as[Option[T]]`), and throws `ConfigException.WrongType` on a value of the wrong type (as ficus did).

- [ ] **Step 1: Pin `SpecialNomination.fromConfig` on the ficus version** (Review Focus 1). `SpecialNominationConfigSpec` cases, each on a `ConfigFactory.parseString` config:
  - a nomination with only `name`: `listTemplate`, `fileTemplate`, `mediaType`, `idPrefix` are `None`; `pages`, `years`, `cities` are `Nil`;
  - every field present (`pages = ["A", "B"]`, `years = [2024, 2025]`, `mediaType = "video"`, `idPrefix = "X-"`, `listTemplate`, `fileTemplate`): read exactly;
  - `pages = []`: `Nil`;
  - `mediaType = "audio"`: throws `IllegalArgumentException` whose message contains `Unknown mediaType 'audio'` and the nomination's name;
  - no `nominations` key: `Seq.empty`;
  - `SpecialNomination.load("wlm_ua.conf")` gives the same nominations, field by field, as before the change (store the expected names and `idPrefix`es of the current file in the spec).
- [ ] **Step 2: Run it.** Expected: PASS on the ficus version (a characterization spec: it pins today's behaviour before the rewrite).
- [ ] **Step 3: Write `ConfigReadsSpec`**: the cases of `DateTimeReadersSpec` (number → `DateTimeParseException`, ISO string → the `ZonedDateTime`, invalid → `DateTimeParseException`, `optLocalDate` of a missing path → `None`) plus, for each `opt…`: missing → `None`, `null` → `None`, present → `Some`, wrong type → `ConfigException.WrongType`. Run: FAIL (no `ConfigReads`).
- [ ] **Step 4: Implement `ConfigReads`**; run `ConfigReadsSpec`. Expected: PASS.
- [ ] **Step 5: Replace ficus** in `SpecialNomination`, `Entry`, `MessageBot` (`Message(subject, body)` read with `c.getConfig(path)`'s `getString("subject")`/`getString("body")`), `Event`, `Pereiaslav`, `EntrySpec`; replace chronoscala in the two specs (`now - 2.months` → `now.minusMonths(2)`); delete `DateTimeReadersSpec`; remove both dependencies.
- [ ] **Step 6: Run the whole suite.** Expected: 0 failed; `SpecialNominationConfigSpec` still passes unchanged; `grep -rn "ficus\|chronoscala" --include=*.scala --include=*.sbt .` finds nothing.
- [ ] **Step 7: Dry-run comparison** as in Task 2 Step 4, `--scenarios cached`. Expected: no differences (the special nominations' reports are in `dry-run/`).
- [ ] **Step 8: Commit and open the pull request** "Read Typesafe Config directly (ficus out); java.time in specs (chronoscala out)".

### Task 4: specs2-mock to mockito-scala

specs2-mock is a thin layer over Mockito with no Scala 3 artifact. mockito-scala (`org.mockito` `mockito-scala` 2.2.5, on mockito-core 5.25.0) is published for both 2.13 and 3, and its `IdiomaticMockito` keeps specs2-mock's stubbing syntax (`mock[T]`, `q.m(args) returns x`, `any[T]`), so the specs keep their shape and the change lands on 2.13, before the switch. Only the core module: `mockito-scala-specs2` depends on `specs2-core` 4.23.0 and would clash with specs2 5 (Task 6). ScalaMock 7.6.3 (2.13 and 3) was weighed and left out: its expectations (`(q.m _).expects(x).returning(y)`) would rewrite every stub, and it has no specs2 integration.

**Files:**
- Modify: `project/Dependencies.scala`, `build.sbt` (`specs2-mock` → `"org.mockito" %% "mockito-scala" % "2.2.5" % Test`)
- Modify: `scalawiki-wlx/src/test/.../stat/StatisticsCsvCacheSpec.scala`, `stat/StatisticsSpec.scala`, `query/MonumentQueryApiSpec.scala`, `MonumentCsvExporterSpec.scala`, `CampaignListSpec.scala`; `scalawiki-bots/src/test/.../museum/PereiaslavSpec.scala`; `scalawiki-core/src/test/.../MwBotSpec.scala` (drop the unused `Mockito` mix-in)

**Interfaces:**
- Produces: specs that mix in `org.mockito.IdiomaticMockito with org.mockito.ArgumentMatchersSugar` instead of `org.specs2.mock.Mockito`; no test helpers of their own. Task 6 needs nothing more than the `%%` artifact resolving to `_3`.

- [ ] **Step 1: Count the verifications** — `grep -c "there was\|Mockito.verify" StatisticsCsvCacheSpec.scala`. Expected: 19 (18 + 1). Record each as (method, arguments, one/no) in the pull request body.
- [ ] **Step 2: Convert `StatisticsCsvCacheSpec`**: the mix-in as above; `mock[T]`, `returns` and `any[T]` stay; `there was one(q).m(args)` → `q.m(args) was called`; `there was no(q).m(args)` → `q.m(args) wasNever called`; the raw `org.mockito.Mockito.verify` (`:206`) → the idiomatic form. A verification wrapped in a specs2 result keeps a specs2 result (`... was called` throws on failure, so end the example with `ok` or the existing matcher).
- [ ] **Step 3: Make it fail for the right reason** — temporarily break one production call the spec checks (e.g. have `StatisticsCsvCache` skip one `imagesWithTemplateByIds`); run the spec. Expected: FAIL on that verification. Revert.
- [ ] **Step 4: Convert the other six specs**; remove `specs2-mock`. Watch `monumentQuery.byMonumentTemplate(date = None)` (`StatisticsCsvCacheSpec.scala:89`, a default argument on a mocked method): if the stub no longer matches, state the argument (`byMonumentTemplate(None, …)` with every parameter) rather than rely on the mock's default-argument getter.
- [ ] **Step 5: Run the whole suite.** Expected: 0 failed, the same number of examples as before (no example dropped); `grep -rn "org.specs2.mock\|there was" --include=*.scala .` finds nothing; the 19 verifications of Step 1 are each a `was called`/`wasNever called` with the same arguments (Review Focus 4).
- [ ] **Step 6: Commit and open the pull request** "specs: mockito-scala instead of specs2-mock".

### Task 5: Syntax for Scala 3, on 2.13

**Files:** the files the survey lists: the 10 procedure-syntax `main` methods (bots), `util/WriteWatcher.scala:134`, `util/AsyncGate.scala:31` (`do … while`), the 59 Unicode arrows (`http-extensions` 56, core 3), `copyvio/CopyVio.scala:18` (typed implicit), the 20 `JavaConverters` files, the ~56 deprecated `.mapValues` and 3 `.filterKeys`; the 148 `must_==` (10 spec files), the `should_===` (`MonumentSpec.scala:219`).

- [ ] **Step 1: Rewrite**: procedure syntax → `: Unit =`; `do body while (cond)` → `while ({ body; cond }) ()`; `⇒`/`←` → `=>`/`<-`; `implicit val sourceReads: Reads[…] =`; `scala.collection.JavaConverters._` → `scala.jdk.CollectionConverters._`; `.mapValues(f)` → `.view.mapValues(f)` and `.filterKeys(p)` → `.view.filterKeys(p)`, adding `.toMap` only where the result was already used as a `Map` by a caller that needs one (a deprecated `mapValues` already returned a `MapView` wrapped as a `Map`; keep each call site's type); `must_==` → `===` and `should_===` → `===` (both specs2 4 and 5 have `===`).
- [ ] **Step 2: Check with the migration flag, locally** — `sbt -batch 'set ThisBuild / scalacOptions += "-Xsource:3"' compile Test/compile 2>&1 | grep -c "scala3-migration\|\[warn\]"`; fix what it reports that Scala 3 would refuse. The flag is not committed.
- [ ] **Step 3: Run the whole suite.** Expected: 0 failed.
- [ ] **Step 4: Dry-run comparison** as in Task 2 Step 4, `--scenarios cached`. Expected: no differences, within budget (the `mapValues` rewrite touches `ImageDB`).
- [ ] **Step 5: Commit and open the pull request** "Syntax that Scala 3 needs, applied on 2.13".

### Task 6: The switch to Scala 3.9.0

**Files:**
- Modify: `project/Dependencies.scala` (`Scala213V` → `Scala3V = "3.9.0"`), `build.sbt` (`scalaVersion := Scala3V`, no `crossScalaVersions`; `scalacOptions` `-release:21` plus `-feature`; specs2 `specs2-core`/`specs2-matcher-extra` 5.11.0)
- Modify: `.scalafmt.conf` (`runner.dialect = scala3`)
- Modify: `.github/workflows/ci.yml` (`sbt -v +test` → `sbt -v test`), `publish.yml` (comment "Scala 2.13" → "Scala 3")
- Modify: `run-stats.sh:22`, `run-stats.ps1:40` (`target/scala-2.13` → `target/scala-3.9.0`), `scripts/profiling/diff-all-images.jsh`, `string-tally.jsh`, `mem-profile.ps1`, `run-jdk-matrix.ps1`, `RUNNING.md`, `README.md`, `CLAUDE.md` (the jar path, "Scala 2.13")
- Modify: the specs using `org.specs2.matcher.MatchResult` (`ParserSpec.scala`, `XmlParserSpec.scala`: specs2 5's `Result`) and `org.specs2.control.NoLanguageFeatures` (`TestHttpClient.scala`: drop the mix-in)
- Modify: whatever the compiler reports (expected spots: `Cmd.scala`'s F-bounded `EnumArg[T]`, Play JSON combinators in `WikiReads.scala`/`MwReads.scala`, implicit resolution)

- [ ] **Step 1: Switch**; `sbt -batch compile > {work}/compile.log 2>&1`. Fix the errors module by module (`http-extensions`, core, dumps, wlx, bots), each fix the smallest that keeps the public name and shape; a change to a public signature is listed in the pull request body with wlxjury's use of it (grep wlxjury's `master`).
- [ ] **Step 2: `sbt -batch Test/compile`** and fix the specs (`MatchResult`, `NoLanguageFeatures`, anything else specs2 5 refuses).
- [ ] **Step 3: Run the whole suite on Scala 3.** Expected: 0 failed; examples counted per module equal Task 5's (an example that cannot run on Scala 3 is listed with its reason, never silently dropped).
- [ ] **Step 4: wlxjury's surface compiles on Scala 3** — a scratch sbt project (outside the repository, Scala 3.9.0, depending on `publishLocal`'d `0.8.0-SNAPSHOT` via `set ThisBuild / version := "0.8.0-SNAPSHOT"`) with one file that uses each item of the design's list and the survey's additions: `MwBot.fromHost`, `MwBot.cache.put(host, Future.successful(bot))(ExecutionContext.parasitic)`, `bot.login`, an Action DSL request with `ListArgs`/`Generator`/`PageIdsParam`/`IiProp`/`rvprop.Content`, `json.Parser`, `MonumentQuery.create`, `CampaignList`, `WithBot`, `import spray.util.pimpFuture` with `.await` and `.await(5.minutes)`, `HttpClient`, `DslQuery`, `SinglePageQuery`, `TemplateParser`, `ImageDB`, `CountryParser`, `ContestStat`, `SpecialNomination.load`. Expected: compiles.
- [ ] **Step 4b: wlxjury's own uses compile on Scala 3** (the design's "scratch branch of wlxjury on Scala 3, not merged"): in a throwaway worktree of wlxjury on a scratch branch (never pushed), set Scala 3.9.0 and `scalawiki.version` to `0.8.0-SNAPSHOT`, and compile. Expected: no error that names a scalawiki symbol, signature or implicit; errors in wlxjury's own code or its other libraries are listed in the pull request body (file and kind), not fixed beyond what lets the compiler reach the files that import scalawiki. Each scalawiki error found is fixed in scalawiki before the pull request opens (the design keeps wlxjury's surface by name and shape); the only exception is one that a syntax adaptation on wlxjury's side removes (the design: wlxjury's own move to Scala 3 "adapts only its syntax"), listed with that adaptation. Remove the worktree, the scratch branch and `~/.ivy2/local/org.scalawiki` afterwards.
- [ ] **Step 5: Commit and open the pull request** "Scala 3.9.0 for every module; specs2 5".

### Task 7: Acceptance and performance check; `0.8.0-M1`

**Files:**
- Create: `docs/migration/perf/phase-1.md` (as `phase-0.md`: jars with sha256, JDKs, scenarios, tables, differences explained)
- Modify: `README.md` (Releases table: a `0.8.x` row: Scala 3.9, Java 21)

- [ ] **Step 1: Build the new jar** at the merged switch commit (`sbt scalawiki-wlx/assembly`; `target/scala-3.9.0/`), sha256 recorded.
- [ ] **Step 2: Run the check** — `compare-runs.sh --old {work}/jars/0.7.0.jar --old-run-stats {work}/run-stats-0.7.0.sh --old-java {jdk17} --new {new jar} --new-java {jdk21} --cache {fresh copy of csv-cache} --http-cache {fresh copy of http-cache} --out {work}/task7-out` with all four scenarios (cached ×3, resync, fresh, wle; fresh takes hours and runs old then new, never at once). Expected: exit 0, or every over-budget metric and every difference explained in `phase-1.md` (edits made on the wikis between the runs are the only expected differences; Task 1's "JDK 21 alone" table tells the JDK's share from Scala 3's).
- [ ] **Step 3: Write `phase-1.md`** and the README row; commit; open the pull request "Phase 1 check: 0.7.0 on JDK 17 against Scala 3.9 on JDK 21" with the tables in its body.
- [ ] **Step 4: Ask the owner** to tag `0.8.0-M1` on the merge commit (owner's step); watch the publish run (tests pass, four artifacts `_3`, version `0.8.0-M1`).
- [ ] **Step 5: Hand over the deployment** (owner's step): JDK 21 on the server, the new jar as `scalawiki-wlx.jar`, then the first week's daily runs compared with the week before (run time, the `Memory:` line), as the design's performance section says.
