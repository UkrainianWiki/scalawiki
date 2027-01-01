# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

scalawiki is a Scala MediaWiki API client, built for batch/parallel data fetching (using generators, unlike most Java clients). It also hosts a substantial application on top: statistics, gallery generation, and list management for Wikimedia photography contests like Wiki Loves Monuments (WLM) and Wiki Loves Earth (WLE), primarily for Wikimedia Ukraine.

## Build system

SBT multi-module project, Scala 3 (3.9.0) only, Java 21 baseline: compiles with `-release:21` (scalac) / `--release 21` (javac), so it emits class file version 65 and may use the Java 21 API; requires Java 21+ to build and run (`build.sbt`'s `initialize` asserts it). CI tests JDK 21.

Modules (`build.sbt`):
- `scalawiki-core` — MediaWiki API client: `MwBot` (the bot/client), DSL for building API queries (`dto/cmd`), JSON parsing (`json`), the transport over [mediawiki4s](https://github.com/UkrainianWiki/mediawiki4s) (`transport`), plain page reads (`http`), wikitext parsing (`wikitext`), page/query abstractions (`query`).
- `scalawiki-dumps` — reading MediaWiki XML dumps.
- `scalawiki-wlx` — contest statistics engine (WLM/WLE): monument lists, image databases, rating, and report generation. Depends on `core`.
- `scalawiki-bots` — CLI bots/utilities built on `core` and `wlx` (education, finance, museum, voting, copyvio bots, Twirl-templated output). Depends on `core` and `wlx`.
- `scalawiki-sql` exists as a directory but is **not** wired into `build.sbt` — treat it as inactive/legacy, don't assume it builds.

### Common commands

```
sbt compile              # compile all modules
sbt test                 # run all tests (CI does this: sbt -v test)
sbt scalawiki-wlx/test   # run tests for one module
sbt "scalawiki-wlx/testOnly org.scalawiki.wlx.MonumentDbSpec"   # run a single spec
sbt assembly             # build fat jars (scalawiki-wlx's assembly main class is org.scalawiki.wlx.stat.Statistics)
sbt scalawiki-wlx/assembly   # just the stats fat jar -> scalawiki-wlx/target/scala-<Scala version>/scalawiki-wlx-<ver>.jar
```

To run the WLM/WLE stats engine **without sbt** (JDK 21+ only), build the fat jar
once and use the `run-stats.sh` / `run-stats.cmd` (Windows) / `run-stats.ps1`
wrappers at the repo root — see `RUNNING.md`.

Tests use specs2 5 (`org.specs2.mutable.Specification`), not ScalaTest. `Test / fork := true` is set globally, and `assembly / test := {}` skips tests during assembly builds.

Tests never use a wiki account and stay off the live wikis by default:
- The forked test JVM gets `-Dscalawiki.anonymous=true`, so `LoginInfo.fromEnv` ignores `SCALAWIKI_LOGIN` / `SCALAWIKI_PASSWORD` and `MEDIAWIKI4S_BOT_USER` / `MEDIAWIKI4S_BOT_PASSWORD` (only `sbt -Dscalawiki.allowTestLogin=true` lifts that; no CI job does).
- Specs that read live wikis at volume (`WlmUaListsSpec`: every WLM-UA 2019 monument list from uk.wikipedia) are skipped unless sbt runs with `-Dscalawiki.live=true`, e.g. `sbt -Dscalawiki.live=true "scalawiki-wlx/testOnly org.scalawiki.wlx.WlmUaListsSpec"`. A new live spec must do the same (`skipAllUnless(sys.props.get("scalawiki.live").contains("true"))`, with the bot and its data `lazy`).
- Container specs (`*ContainerSpec`) run the bots and every kind of write against a real MediaWiki in Docker, only with `-Dscalawiki.container=true`: `sbt -Dscalawiki.container=true "testOnly *ContainerSpec"`. Testcontainers starts one wiki per module (`WikiContainer` in core's tests, MediaWiki 1.47 pinned by digest) on the loopback interface, with accounts and passwords made at its start, and removes it afterwards; without Docker they fail. The test JVM then resolves no host but `localhost`, so a bot with a built-in address cannot reach a real wiki; `WikiContainer` does not start in a JVM that can find one (an IDE run with the switch alone). A new one extends `ContainerSpec`, uses page names of its own, reads the result back with `wiki`, and waits for the wiki's lists (categories, links, recent changes) with `eventually`.

CI (`.github/workflows/ci.yml`) runs `sbt -v test` on JDK 21 (a one-entry matrix) and the container specs in a job of their own, with actions pinned by commit SHA.

Line endings: `.gitattributes` stores and checks out every text file with LF (`* text=auto eol=lf`), since specs compare multi-line string literals with LF output. A Windows checkout made before it (CRLF files, so `RatingListFillerSpec` / `AuthorsContributedSpec` fail) needs a re-checkout: with a clean tree, `git rm -r --cached -q . && git reset --hard`.

## Architecture

### Core MediaWiki client (`scalawiki-core`)

- `MwBot` (trait) / `MwBotImpl` — the central API client. Created via `MwBot.fromHost(...)` or `MwBot.create(...)`; instances are cached per-site domain (`MwBot.cache`). Sends everything through a mediawiki4s `Wiki[Future]` (`transport/WikiConfigs` has its configuration), which logs in, keeps the tokens, retries a busy wiki, and sends the writes of a wiki one at a time. All bots share one backend over the JDK's HTTP client (`transport/JavaBackend`): at most 2 requests in flight per host, and only daemon threads, so a `main` must wait for its futures. Nothing above it retries a request; `edit/PageUpdater` reads a page again after an edit conflict and edits anew.
- Requests are modeled as a typed DSL under `dto/cmd` (`Action`, `Query`, `ListParam`, `Prop`, etc.) rather than raw string params — e.g. `dto/cmd/query/list/CategoryMembers.scala`, `dto/cmd/query/prop/ImageInfo.scala`. `DslQuery` (`query/DslQuery.scala`) turns an `Action` into paginated HTTP calls and accumulates results into `Page`/`PageList` objects.
- JSON responses are parsed with Play JSON `Reads` defined in `json/MwReads.scala`.
- `query/PageQuery` / `SinglePageQuery` give a fluent, higher-level API on top of `DslQuery` (`bot.page("title").edit(...)`, etc.) — see `ActionLibrary` for usage examples like `message()`/`email()`.
- `LoginInfo.fromEnv()` reads bot credentials from environment variables for authenticated sessions: `SCALAWIKI_LOGIN` and `SCALAWIKI_PASSWORD`, else `MEDIAWIKI4S_BOT_USER` and `MEDIAWIKI4S_BOT_PASSWORD`.
- **Logging**: `scalawiki-core/src/main/resources/logback.xml` sends everything at INFO to a rolling `logs/scalawiki.log` while the console (stderr) only shows WARN+. Each module with tests ships a `logback-test.xml` (console only) so test output is unaffected. `MwBot.log` is the SLF4J logger `org.scalawiki.MwBotImpl`, which the request lines come from; `scripts/compare/summarize.py` counts them. mediawiki4s logs to the JDK's `System.Logger`, which `slf4j-jdk-platform-logging` passes to SLF4J as `ua.org.wikimedia.mediawiki4s`: API warnings at WARN, retries and new logins or tokens at INFO.

### Contest statistics engine (`scalawiki-wlx`)

This is the most actively developed part of the codebase. Rough data flow:

1. **Monument lists**: `MonumentQuery` fetches/parses monument list pages from wiki (via `WlxTemplateParser`/`WlxTableParser`) into `Monument` DTOs; `MonumentDB` indexes them by id/region/type for a given `Contest`.
   - **Monument CSV cache** (on by default, same `--no-csv-cache` toggle): `MonumentDbCache` serializes parsed monuments to `csv-cache/<campaign>-monuments.csv`, each row tagged with its source page + that page's `page_revid`/`page_ts` (`otherParams` as a JSON column, `listConfig` re-attached on read). `stat/cache/MonumentDbProvider` (`.gather()`) drives it: with a cache present it runs a cheap `MonumentQuery.listPageRevs` (`embeddedin` id+timestamp sweep, no content), refetches only pages whose revid changed via `MonumentQuery.monumentsByPages`, drops pages a complete sweep confirms are gone (a short sweep never mass-deletes), reuses the rest, rewrites the cache; any sync error falls back to a full fetch. `--monument-cache-refresh` (or `--csv-cache-refresh`) forces the full path.
2. **Images**: `ImageQuery` fetches uploaded contest images from Commons; `ImageDB` (`ImageDB.scala`) wraps them, applying eligibility filters — monument id matching, minimum resolution (`minMpx`), "taken after deadline" checks, ineligible-submission categories, etc. `sansIneligible`/`ineligible` are the key derived collections other reports read from.
   - **Image CSV cache** (on by default, `stat/cache/ImageDbProvider` + `ImageCsvExporter`/`ImageCsvImporter`): built `Image` DBs are serialized to `csv-cache/<campaign>-<year>-images.csv` (+ `-all-images.csv`, holding only the all-time images that are in no per-year CSV — the all-time DB is read as the per-year images plus those; an older full-format file is rewritten on first read); later runs read those and skip the sequential JSON parse. Each row stores the file's `last_revid` / `last_revision_ts`. The current year is always incrementally synced (`ImageDbProvider.syncImageDb`): a cheap `ImageQuery.imageIdsFromCategory` sweep returns id + latest revision per file, so new / changed (revid differs) / deleted files are reconciled. Of the files a complete sweep no longer lists, those Commons no longer has (`ImageQuery.missingPageIds`, by page id) were deleted and move to `csv-cache/<campaign>-<year>-deleted-images.csv` (`-all-deleted-images.csv` for the all-images CSV; `DeletedImagesCsv`, with a `deleted_detected` date); `--deleted-images` publishes them (`stat/reports/DeletedImages`). Past years and the all-images CSV are frozen unless `--csv-cache-resync` runs the same sweep against them (`--csv-cache-resync-interval N` limits that to every N days, dated in `csv-cache/<campaign>-resync.date`; the server's daily cron uses 7) (rows with no `last_revid` fall back to `contestEndInstant(year)`). Past years are loaded as slim `Image`s (`ImageCsvImporter.slim`: only the fields past-year reports/ratings/eligibility read) unless `--export-images-csv` needs them whole — never write a slim image back to a CSV. `--csv-cache-resync` keeps them slim (diffing against revisions read alongside, `ImageCsvImporter.imagesWithRevisionsFromCsv`): an unchanged year isn't rewritten, a changed one is re-read in full only to rewrite its CSV. All CSV reads in a run share one `ImageCsvImporter.ValuePool`, so repeated authors/categories/monument ids are held once. A CSV whose header lacks a column `ImageCsvExporter` now writes (e.g. `media_type`) is treated as absent and refetched whole, past years included (`ImageCsvImporter.hasCurrentColumns`). `--no-csv-cache` / `--csv-cache-refresh` / `--csv-cache-resync` / `--csv-cache-dir` control it. See `RUNNING.md`.
3. **Coordination**: `stat/Statistics.scala` ties monument and image queries together per year into a `ContestStat` (current-year DB, all-time DB, and per-year DBs), asynchronously via `gatherData` — a thin wirer that delegates to `stat/cache/MonumentDbProvider` and `stat/cache/ImageDbProvider` (which own the CSV caches + wiki resync) and to `stat/reports/ReportRunner` (which runs the reports and waits for publishing).
4. **Reports**: `stat/reports/` (e.g. `Output.scala`, `ReporterRegistry`) turns a `ContestStat` into wiki-markup tables, galleries, and rating outputs. `stat/rating/` computes per-participant/per-place scoring (`RateConfig`, `PerPlaceStat`).
5. **CLI entry point**: `stat/Statistics` (companion `object`, `def main`) is invoked via `StatParams`/`StatConfig` (Scallop-based CLI, see `StatParams.scala`) — flags like `--campaign`, `--year`, `--region`, `--gallery`, `--regional-stat`, `--min-mpx` select which reports run. `Statistics.run` is synchronous (`Await` on `gatherData`, then hands the `ContestStat` to `ReportRunner`, which runs the reports, drives `WriteWatcher.awaitQuiescence`, and prints a `=== Publish summary ===`).
   - **Console progress**: `stat/progress/Progress` (a thin wrapper over `me.tongfei:progressbar`) is the only thing that writes progress to the screen (stderr). `Statistics`, the `stat/cache` providers, `ReportRunner` and `ReporterRegistry` call `Progress.phase` / `Progress.bar` around the fetch and report stages. With no TTY or `--no-progress` it degrades to throttled INFO lines in the log. `--verbose` lifts the console log threshold to INFO.

`dto/Contest`, `dto/Country`, and the KOATUU/KATOTTH parsers (`dto/Katotth*`, `dto/Koatuu*`) encode Ukraine's administrative-division hierarchies used to bucket monuments/images by region.

### Bots (`scalawiki-bots`)

Standalone CLI utilities grouped by domain under `bots/{edu,finance,museum,np,stat,vote}` and a `copyvio` checker, generally combining `core` (wiki I/O) with `wlx` (contest data) and Apache POI (`Poi.*` deps) for spreadsheet I/O. Uses Twirl templates (`SbtTwirl` plugin) for text templating.

## Repo hygiene note

The working tree in this checkout tends to accumulate generated/output artifacts at the repo root from manual stats runs — the `csv-cache/` directory (and `http-cache/`, left by older versions), stale `*.cache` files (from the old ChronicleMap cache), gallery images (`*.png`), report files (`most.wiki`, etc.), JVM crash logs (`hs_err_pid*.log`), heap/thread dumps. These are run artifacts, not source; don't assume untracked files at the root are meaningful to a given task unless the user points at them.
