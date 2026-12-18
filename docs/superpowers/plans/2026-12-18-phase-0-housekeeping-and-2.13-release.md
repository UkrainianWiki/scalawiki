# Phase 0: housekeeping and the last 2.13 release — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Land the pending work on `master`, publish the last Scala 2.13 release (`0.7.0`, Java 17) to GitHub Packages for wlxjury, record the performance baseline later phases are measured against, and clear the stale pull requests and issues.

**Architecture:** No product code changes beyond the pending pull requests. The `fory` and `streams` branches are left as they are. New: a publishing setup (sbt-dynver, a tag-triggered publish workflow) taken from wlxjury's drafts, and a comparison tool (`scripts/compare/`) that runs two wlx jars on copies of a `csv-cache/` and reports dry-run differences, time, memory and API requests.

**Tech Stack:** sbt 1.10.6, Scala 2.13.15, Java 17, specs2, GitHub Actions, GitHub Packages (Maven), bash, Python 3 (stdlib only).

**Spec:** `docs/superpowers/specs/2026-12-18-mediawiki4s-migration-design.md` (Phase 0, "Acceptance check", "Performance check").

## Global Constraints

- `master` takes changes through pull requests only, squash-merged ("Squash and merge"); never push to `master`; never merge a pull request (no `gh pr merge`, no auto-merge) until the owner approves merging that pull request in the conversation; green CI or a finished task is not an approval.
- Every review thread (CodeRabbit's or a person's) gets a reply and is resolved before merge: the fixing commit, a recorded follow-up, or the reason it does not apply.
- No account names, personal paths, home folders or personal contacts in files, commit messages or pull request texts. Before each push run `python3 -I {mediawiki4s}/scripts/check-private-strings.py --range origin/master..HEAD` from the scalawiki checkout (the list lives outside both repositories); a hit is fixed, never bypassed, and its matched text is never printed or quoted.
- The 2.13 line stays on Java 17 (`-release:17`): wlxjury and the server run 17.
- Release versions come only from plain tags without `v` (`0.7.0-M1`, `0.7.0`); no snapshot is published; a published version is never moved or deleted; a fix is a new tag.
- Published: `http-extensions`, `scalawiki-core`, `scalawiki-dumps`, `scalawiki-wlx`. Not published: the root aggregate and `scalawiki-bots`.
- Tests and workflows use Wikimedia anonymously: no `SCALAWIKI_LOGIN`/`SCALAWIKI_PASSWORD` or other wiki credential in any workflow, script or comparison run.
- Never print a token or credential (no `gh auth token`, no echo of `GITHUB_TOKEN`).
- Commit messages end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`; pull request bodies end with `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
- The owner's steps (approvals, tags, server deployment, `secrets.env`) are asked for, never done by the agent.

## Review Focus

1. **Two tags on one commit** (`0.7.0-M1` and `0.7.0`): `git describe` may pick either, so the publish workflow would refuse the second. `0.7.0` goes on a later commit than `0.7.0-M1` (Task 8), and Task 6 checks the guard in a scratch clone.
2. **wlxjury's pinned commit disappearing:** wlxjury's CI fetches `25951dbe` by SHA; a squash merge of `page-categories` followed by deleting the branch would make it unreachable. The branch stays until wlxjury builds from the package (Task 2 checks it is still advertised).
3. **What the POM pulls in:** a published POM must name no repositories, must not depend on `scalawiki-bots`, and `scalawiki-core`'s must depend on `http-extensions` (Task 6 reads the generated POMs).
4. **A snapshot or dirty tree published:** the publish workflow must refuse anything but an exact tag on a clean tree (Task 6 tries an untagged and a dirty tree in a scratch clone).
5. **A failed or out-of-memory run reported as numbers:** the comparison must mark a run that exited non-zero, or has no `Memory:` line, as failed, never as fast or small (Task 5 tests it).

---

### Task 1: Land #733 (stable gallery order); the branch `daily-server-run` is kept

**Files:** none changed by the agent (pull request #733, branch `stable-gallery-order`).

**Interfaces:**
- Produces: `master` containing `d568c97e`'s change (`ImageDbProvider` keeps a refetched image in its cached position); the branch `daily-server-run` kept (the owner's decision: plans, docs and history refer to it); the daily server job itself is unchanged.

- [ ] **Step 1: Check the pull request is ready**

Run: `gh pr view 733 -R UkrainianWiki/scalawiki --json mergeable,statusCheckRollup,reviewThreads` (or `gh api graphql` for threads).
Expected: `MERGEABLE`, every check `SUCCESS` or `NEUTRAL`, every review thread resolved (reply and resolve any open one first).

- [ ] **Step 2: Ask the owner to approve merging #733**, then squash-merge it once approved: `gh pr merge 733 -R UkrainianWiki/scalawiki --squash`.

- [ ] **Step 3: Confirm `daily-server-run` adds nothing to `master`**

Run: `git fetch origin && git diff origin/master origin/daily-server-run --stat`
Expected: no output (the two merge commits of `daily-server-run` carry only #733 and changes already on `master`).

- [ ] **Step 4: Build the baseline jar** that Task 7 needs if the owner cannot provide the deployed one: a scratch worktree at `origin/daily-server-run` (`d568c97e`), `sbt scalawiki-wlx/assembly`, the jar kept outside the repository.

- [ ] **Step 5: Ask the owner** to build the server jar from `master` from now on. `daily-server-run` is kept, not deleted (the owner's decision, 2026-12-18: plans, docs and history refer to it).

### Task 2: Land `page-categories` (wlxjury's pinned commits)

**Files:** none changed by the agent (branch `page-categories`: `71182cad` "parse page categories (prop=categories)", `25951dbe` "query param to resolve redirects").

**Interfaces:**
- Produces: `master` with `prop=categories` parsing and the `redirects` query parameter, which wlxjury's code uses (`project/scalawiki.sha` in wlxjury is `25951dbe…`).

- [ ] **Step 1: Open the pull request**

```bash
gh pr create -R UkrainianWiki/scalawiki --base master --head page-categories \
  --title "core: page categories (prop=categories) and the redirects parameter" \
  --body-file {body}   # what the two commits add; that wlxjury builds against 25951dbe; ends with the Claude Code line
```

- [ ] **Step 2: Wait for CI and CodeRabbit**; answer and resolve every thread.

Expected: the CI check green (`sbt +test`, JDK 11 on today's `master` workflow).

- [ ] **Step 3: Ask the owner to approve merging it**, then squash-merge it. Do not delete the branch (`gh pr merge … --squash` without `--delete-branch`).

- [ ] **Step 4: Check wlxjury's pin is still reachable**

Run: `git ls-remote origin refs/heads/page-categories`
Expected: `25951dbe1e05bc195b8719e2edbb08464f0ea932	refs/heads/page-categories`. The branch is deleted only after wlxjury's CI no longer fetches the SHA (wlxjury plan, step A5 or A6).

### Task 3: Land #734 (no account names or personal paths)

**Files:** none changed by the agent (pull request #734, branch `scrub-account-names`).

**Interfaces:**
- Produces: the User-Agent's contact read from `SCALAWIKI_USER_AGENT` (documented in `RUNNING.md`); personal pages and paths from arguments, config or environment variables (`PEREIASLAV_HOME`, `PEREIASLAV_TABLE_PAGE`, `PEREIASLAV_TEST_PAGE`, `FLASHMOB_*`, `CsvComparator <bank csv> <app csv>`, `GlobalContrib <user>`).

- [ ] **Step 1: Bring it up to date with `master`** (after Tasks 1 and 2): `gh pr update-branch 734 -R UkrainianWiki/scalawiki` or a merge of `origin/master` into the branch; CI green.

- [ ] **Step 2: Run the private-strings check over its range**

Run (in a checkout of the branch): `python3 -I {mediawiki4s}/scripts/check-private-strings.py --range origin/master..HEAD`
Expected: exit 0. A hit (file, line and category only) is fixed on the branch.

- [ ] **Step 3: Ask the owner to approve merging #734**, then squash-merge it.

- [ ] **Step 4: Tell the owner what the server needs before the next jar is deployed:** `SCALAWIKI_USER_AGENT` with the operator's contact in `secrets.env` (Wikimedia's User-Agent policy), and the other variables only for the bots that use them.

### Task 4: Land #728 (Java 17 baseline)

**Files:** pull request #728, branch `java17`; the conflict resolution only.

**Interfaces:**
- Produces: `-release:17`; CI matrix JDK 17 and 21 on `ubuntu-24.04` with actions pinned by SHA (checkout `fbc6f3992d24b796d5a048ff273f7fcc4a7b6c09` v5.1.0, setup-java `b6effb05e454b25005698d916606bdc6ffcbf961` v5.7.0, setup-sbt `ecad189dd245444b9ae0a0cd5922fd938b88906f` v1.5.12); tests anonymous (`-Dscalawiki.anonymous=true`, live specs behind `-Dscalawiki.live=true`); `sbt-bintray`, dead resolvers and `appveyor.yml` gone; `scalawiki-core/src/it/**` deleted.

- [ ] **Step 1: Merge `origin/master` into `java17`**

Expected conflicts: modify/delete on `scalawiki-core/src/it/scala/org/scalawiki/BaseIntegrationSpec.scala`, `EditEncodingIntegrationTest.scala`, `EditTokensIntegrationTest.scala` (#734 edited them, #728 deletes them). Resolve by keeping the deletion: `git rm` the three files, then commit the merge.

- [ ] **Step 2: Build and test locally on JDK 17**

Run: `sbt -v +test`
Expected: all tests pass, `WlmUaListsSpec` skipped; `javap -v` of any class under `scalawiki-core/target/scala-2.13/classes` shows `major version: 61`.

- [ ] **Step 3: Push, wait for CI (both JDKs) and CodeRabbit**, answer and resolve threads; run the private-strings check over the range.

- [ ] **Step 4: Ask the owner to approve merging #728**, then squash-merge it.

### Task 5: The comparison tool (`scripts/compare/`)

**Files:**
- Create: `scripts/compare/compare-runs.sh` — runs the scenarios for two jars and writes the report
- Create: `scripts/compare/summarize.py` — reads run folders, writes one markdown section per scenario, checks budgets
- Create: `scripts/compare/test_summarize.py` — unit tests (stdlib `unittest`)
- Create: `scripts/compare/fixtures/{ok-old,ok-new,oom,failed-exit}/` — small sample run folders
- Modify: `RUNNING.md` — a section "Comparing two builds" (what it runs, how long, the budgets)
- Modify: `.github/workflows/ci.yml` — a step `python3 -I -m unittest discover -s scripts/compare -p 'test_*.py'`

**Interfaces:**
- Consumes: the server scripts `scripts/server/wlx-daily.sh` and `scripts/server/wlx-resync.sh` as they are (they take extra arguments and read the jar from `SW_JAR`); `run-stats.sh`.
- Produces, for every later phase:
  - `scripts/compare/compare-runs.sh --old {jar} --new {jar} --cache {csv-cache dir} --out {dir} [--scenarios cached,resync,fresh,wle] [--wle-year {year}]` → `{out}/report.md`; exit 0 within budget, 1 if a run failed, 2 if over budget.
  - A run folder: `{out}/{scenario}/{old|new}-{n}/` holding the copied scripts, its `csv-cache/`, `dry-run/`, `logs/`, `time.txt` (`/usr/bin/time -v` output) and `exit.txt` (the exit status).
  - `python3 -I scripts/compare/summarize.py --scenario {name} --old {dir}... --new {dir}... [--allow-extra {host}={n}]... [--memory-budget 5] [--time-budget 10]` → a markdown section on stdout; exit 0/1/2 as above.
  - The metrics' sources, which later phases must keep emitting in the same form: wall time and maximum RSS from `time.txt` (`Elapsed (wall clock) time`, `Maximum resident set size (kbytes)`); the `Memory: heap peak … MB, max after GC … MB, limit … MB (committed … MB); GC: … collections, … s, process peak RSS … MB` line (`MemoryStats.report`); phase times from `DONE  {label} ({secs}s)` lines (`Progress.emitDone`); API requests per host from the `{host} GET url:` and `{host} POST equivalent to:` lines (`MwBotImpl.get`/`post`); a cache hit's `cached {host} POST equivalent to:` line (`CachedBot.post`) sent nothing and is not a request.

- [ ] **Step 1: Write the failing tests** in `scripts/compare/test_summarize.py`:
  - `test_reads_metrics`: `fixtures/ok-old` gives wall 120.0 s, max RSS 1450 MB, max after GC 610 MB, heap peak 820 MB, GC 41 collections and 2.3 s, phases `{"Fetching monument lists": 12.5, "Fetching images": 61.0, "Generating reports": 30.2}`, requests `{"commons.wikimedia.org": 214, "uk.wikipedia.org": 37}`.
  - `test_median_of_runs`: three runs with walls 100, 130, 110 → 110.
  - `test_within_budget`: old `ok-old`, new `ok-new` (wall +6 %, max after GC +3 %, same requests) → exit 0, a table row `| wall time | 120.0 s | 127.2 s | +6.0 % |`.
  - `test_over_budget`: new max after GC +8 % → exit 2, the row marked `**over budget**`.
  - `test_extra_requests_allowed`: new has 3 more `uk.wikipedia.org` requests; exit 2 without `--allow-extra uk.wikipedia.org=3`, exit 0 with it.
  - `test_failed_run`: `fixtures/failed-exit` (`exit.txt` = 1) → exit 1, the section says `run failed (exit 1)` and shows no numbers for it.
  - `test_oom_run`: `fixtures/oom` (`exit.txt` = 3, no `Memory:` line, `java.lang.OutOfMemoryError` in the log) → exit 1, `out of memory`.

- [ ] **Step 2: Run them to see them fail**

Run: `python3 -I -m unittest discover -s scripts/compare -p 'test_*.py' -v`
Expected: failures for a missing `summarize` module.

- [ ] **Step 3: Implement `summarize.py`**: functions `read_run(path) -> Run` (a dataclass of the metrics above, `failed: str | None`), `median_run(runs) -> Run`, `compare(old, new, memory_budget, time_budget, allow_extra) -> (rows, status)`, `main(argv) -> int`. Budgets: max after GC and max RSS at most `memory_budget` % above old; wall time and every phase at most `time_budget` % above old; requests per host at most old plus the allowed extra. A phase present on one side only is listed, not budgeted.

- [ ] **Step 4: Run the tests to see them pass** (same command). Expected: 7 tests OK.

- [ ] **Step 5: Write `compare-runs.sh`** (bash, `set -euo pipefail`):
  - for each side and scenario, a fresh run folder with copies of `scripts/server/wlx-daily.sh`, `scripts/server/wlx-resync.sh` and `run-stats.sh`, and a copy of `--cache` (an empty `csv-cache/` for `fresh`);
  - environment: `env -u SCALAWIKI_LOGIN -u SCALAWIKI_PASSWORD SW_JAR={jar} JAVA_OPTS='-Xmx1g'` (the scripts add `-XX:+ExitOnOutOfMemoryError`; `run-stats.sh` adds string deduplication, headless and UTF-8);
  - scenarios: `cached` = `wlx-daily.sh --dry-run`, three runs per jar, alternating old and new; `resync` = `wlx-resync.sh --dry-run`, once per jar; `fresh` = `wlx-daily.sh --dry-run` on an empty cache, once per jar, old then new; `wle` = `run-stats.sh --campaign wle-ua --year {wle-year} --regional-stat --authors-stat --special-nominations --dry-run --no-progress`, once per jar;
  - each run under `/usr/bin/time -v -o time.txt`, its status in `exit.txt`; never two runs at once;
  - after each scenario, `diff -r` of the first old and new runs' `dry-run/` and `csv-cache/` (the list of differing files and their count, into `report.md`), then `summarize.py` for the scenario, appended to `report.md`;
  - the overall exit status is the worst of the scenarios'.

- [ ] **Step 6: Smoke-test the script** with the same jar on both sides, scenario `cached` only, on a small cache (a copy holding only the current year's CSVs and the monument CSV):

Run: `scripts/compare/compare-runs.sh --old {jar} --new {jar} --cache {small cache} --out {scratch}/smoke --scenarios cached`
Expected: exit 0 (or 2 only from network noise on time, which is then re-run); `report.md` lists no dry-run differences beyond wiki edits made between the runs.

- [ ] **Step 7: Document it in `RUNNING.md`** (purpose, scenarios, budgets 5 % memory and 10 % time, that the `fresh` scenario fetches every year from Commons and takes hours, that runs are anonymous) and add the unit tests to `ci.yml`.

- [ ] **Step 8: Commit, open the pull request, land it** (private-strings check, CI, threads, the owner's approval, squash).

```bash
git add scripts/compare RUNNING.md .github/workflows/ci.yml
git commit -m "scripts: compare two wlx builds (dry-run output, time, memory, API requests)"
```

### Task 6: Publishing to GitHub Packages

**Files:**
- Modify: `build.sbt` — the settings of wlxjury's `docs/plans/ci-drafts/scalawiki/publishing.diff`: `ThisBuild / dynverVTagPrefix := false`, `dynverSeparator := "-"`, `dynverSonatypeSnapshots := true`, `versionScheme := Some("early-semver")`, `publishMavenStyle := true`, `publishTo := Some("GitHub Packages" at "https://maven.pkg.github.com/UkrainianWiki/scalawiki")`, `credentials` from `GITHUB_TOKEN` (realm `GitHub Package Registry`, host `maven.pkg.github.com`, user `GITHUB_ACTOR` or `token`), `pomIncludeRepository := { _ => false }`, `homepage`, `scmInfo`; `version := "0.7.0-SNAPSHOT"` removed from `commonSettings`; `publish / skip := true` on the root and `scalawiki-bots`.
- Modify: `project/plugins.sbt` — `addSbtPlugin("com.github.sbt" % "sbt-dynver" % "5.1.0")` (`sbt-bintray` is already gone with #728).
- Create: `.github/workflows/publish.yml` — wlxjury's draft `docs/plans/ci-drafts/scalawiki/.github/workflows/publish.yml`, with its actions pinned by the same SHAs as `ci.yml` and `java-version: 17`.
- Modify: `README.md` — how to depend on a release (the resolver and a classic PAT with `read:packages`); `RUNNING.md` unchanged.

**Interfaces:**
- Consumes: Task 4's build (`-release:17`, no `sbt-bintray`).
- Produces: a tag push of `X.Y.Z[-suffix]` publishes `org.scalawiki:{http-extensions,scalawiki-core,scalawiki-dumps,scalawiki-wlx}_2.13:X.Y.Z[-suffix]`; the workflow refuses a version that is not exactly the tag or is a snapshot.

- [ ] **Step 1: Apply the settings and the workflow** on a branch `publishing` from `master`.

- [ ] **Step 2: Check the versions in a scratch clone** (so `~/.ivy2/local` keeps the developers' snapshot: run with `-Dsbt.ivy.home={scratch}/ivy`):
  - untagged commit: `sbt -batch 'print scalawiki-core/version' 'print scalawiki-core/isSnapshot'` → a version ending `-SNAPSHOT`, `true`; `sbt -batch dynverAssertTagVersion` fails;
  - `git tag -a 0.7.0-M1 -m 0.7.0-M1` on HEAD: version `0.7.0-M1`, `isSnapshot` `false`, `dynverAssertTagVersion` passes;
  - the same tag with an uncommitted change in a tracked file: a `-SNAPSHOT` version;
  - a second tag `0.7.0` on the same commit: record which version sbt prints; the workflow's check must then refuse at least one of the two tags (this is why Task 8 puts `0.7.0` on a later commit).

- [ ] **Step 3: Read the POMs** after `sbt -Dsbt.ivy.home={scratch}/ivy publishLocal` on the tagged scratch clone:

Expected: artifacts for exactly `http-extensions_2.13`, `scalawiki-core_2.13`, `scalawiki-dumps_2.13`, `scalawiki-wlx_2.13`; no POM has a `<repositories>` element; `scalawiki-core`'s POM depends on `org.scalawiki:http-extensions_2.13:0.7.0-M1`; no POM names `scalawiki-bots`.

- [ ] **Step 4: Validate the workflow's syntax** with `actionlint .github/workflows/publish.yml` if available, else by reading it against `ci.yml`; check it passes no wiki credential and has `permissions: contents: read, packages: write` only.

- [ ] **Step 5: Commit, open the pull request, land it** (private-strings check, CI, threads, the owner's approval, squash).

```bash
git add build.sbt project/plugins.sbt .github/workflows/publish.yml README.md
git commit -m "build: versions from tags, publish releases to GitHub Packages"
```

### Task 7: Baseline and acceptance of the 2.13 line

**Files:**
- Create: `docs/migration/perf/phase-0.md` — the comparison report of this task, kept as the baseline for phase 1.

**Interfaces:**
- Consumes: Task 5's `compare-runs.sh`; the owner's copies of the server's `csv-cache/` and `http-cache/`.
- Produces: `docs/migration/perf/phase-0.md`: per scenario, the numbers of the deployed jar and of the release candidate, which phase 1 compares against.

- [ ] **Step 1: Ask the owner for a copy of the server's `csv-cache/`** (images and monuments; WLE Ukraine CSVs if the server has them), placed outside the repository. Ask too for a copy of the server's `http-cache/` (the request cache `CachedBot` keeps; `wlx-daily.sh` prunes it at 14 days): without it the old jar's baseline sends requests the server answers from that cache.

- [ ] **Step 1b: Extend `compare-runs.sh` for the request cache**, in a pull request of its own with its tests (`test_summarize.py`, `test_compare_runs.py`) written first: `--http-cache {dir}` gives each cached and resync run its own copy of that folder (as `csv-cache/`); without it each jar first makes one unmeasured warm-up run whose `http-cache/` seeds its runs. `summarize.py` reports cache hits per host (`cached {host} POST equivalent to:` lines) as rows of their own, not budgeted, and `--cache-removed` (from phase 2, where the new jar has no request cache) allows the old jar's cache hits as requests, on top of `--allow-extra`.

- [ ] **Step 2: Get the two jars.** `old`: the jar the server runs now, which the owner provides, or else the one Task 1 Step 4 built from `daily-server-run`. `new`: `origin/master` after Tasks 1–6. Each built with `sbt scalawiki-wlx/assembly`.

- [ ] **Step 3: Run the comparison**

Run: `scripts/compare/compare-runs.sh --old {old jar} --new {new jar} --cache {copy} --http-cache {http-cache copy} --out {scratch}/phase-0 --scenarios cached,resync,fresh,wle --wle-year 2026`
Expected: exit 0. Dry-run differences only from edits made on the wikis between runs (phase 0 changes no report). A difference or an over-budget number is explained in the report before going on.

- [ ] **Step 4: Commit the report** as `docs/migration/perf/phase-0.md` (report text only: no folder listings with local paths), in a pull request; land it (the owner's approval, squash). It is on `master` before the release tag.

### Task 8: Release `0.7.0-M1`, then `0.7.0`, and pin wlxjury

**Files:** none in scalawiki except a release note; wlxjury changes follow wlxjury's own plan (`docs/plans/2026-11-03-ci-and-scalawiki-packages.md`, steps U5, U6, A4, A5/A6).

**Interfaces:**
- Consumes: Task 6's publish workflow; Task 7's accepted `master`.
- Produces: the published `0.7.0`, the branch `0.7.x` for 2.13 fixes, wlxjury on the package.

- [ ] **Step 1: Ask the owner to tag `0.7.0-M1`** on `master`'s head: `git tag -a 0.7.0-M1 -m 0.7.0-M1 {sha}` and `git push origin refs/tags/0.7.0-M1` (wlxjury plan, U5).

- [ ] **Step 2: Watch the publish run**

Run: `gh run list -R UkrainianWiki/scalawiki --workflow publish.yml --limit 1`, then `gh run watch {id}`.
Expected: success; `gh api /orgs/UkrainianWiki/packages?package_type=maven --jq '.[].name'` lists `org.scalawiki.http-extensions_2.13`, `org.scalawiki.scalawiki-core_2.13`, `org.scalawiki.scalawiki-dumps_2.13`, `org.scalawiki.scalawiki-wlx_2.13`.

- [ ] **Step 3: wlxjury on `0.7.0-M1`**, as its plan says: the owner checks package access (U6); the throwaway read test (A4); then A5 (the package) or A6 (from source by tag). A wlxjury pull request, landed under wlxjury's rules; its CI green.

- [ ] **Step 4: The release commit for `0.7.0`**: a pull request adding a "Releases" section to `README.md` (`0.7.0`: the last Scala 2.13 and Java 17 release; later releases are Scala 3) — this gives `0.7.0` its own commit, apart from `0.7.0-M1`'s. Land it (the owner's approval, squash).

- [ ] **Step 5: Ask the owner to tag `0.7.0`** on that commit and push the tag; watch the publish run as in Step 2.

- [ ] **Step 6: Create the branch `0.7.x`** at the `0.7.0` tag (`git push origin refs/tags/0.7.0^{commit}:refs/heads/0.7.x`, with the owner's agreement), and point wlxjury at `0.7.0` (a wlxjury pull request changing `ScalawikiVersion`).

- [ ] **Step 7: Ask the owner to deploy** the `0.7.0` jar (`sbt scalawiki-wlx/assembly` at the tag) with `SCALAWIKI_USER_AGENT` set, and watch the first real daily run: compare its run time and `Memory:` line with the week before (design, "Performance check").

### Task 9: Close stale pull requests and review the issues

**Files:** none.

**Interfaces:**
- Produces: only the pull requests and issues that later phases still need stay open.

- [ ] **Step 1: Close #678, #652 and #393 with a comment each**, branches kept:
  - #678: its commits are already on `master`;
  - #652: the DuckDB experiment is not taken up; the branch stays;
  - #393: SQL dump parsing, conflicting since 2023; the branch stays for reference.

- [ ] **Step 2: Close every open Scala Steward pull request** (`gh pr list -R UkrainianWiki/scalawiki --author app/scala-steward --state open`) with one comment: the Scala 3 migration (phase 1 of `docs/superpowers/specs/2026-12-18-mediawiki4s-migration-design.md`) replaces most of these dependencies; Steward resumes on the Scala 3 build.

- [ ] **Step 3: Draft the issue review** as a table (issue, decision, reason) and show it to the owner before acting:
  - fixed by phase 2, kept open with a comment naming the phase: #2, #3, #43, #44, #47, #52;
  - fixed by phase 3, kept open with a comment: #11, #18, #41, #236;
  - closed as not needed: #49 (response caching; wlx's CSV caches);
  - every other open issue: keep (with a line why) or close (with a line why), the owner deciding.

- [ ] **Step 4: Apply the owner's decisions**: comment and close or comment and keep, one issue at a time.
