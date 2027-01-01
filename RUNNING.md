# Running WLM/WLE statistics without sbt

The stats engine (`org.scalawiki.wlx.stat.Statistics`) can be run from a single
self-contained fat jar. Only a **JDK/JRE 21+** is required at run time — sbt is
needed once to build the jar, and never again unless the code changes.

## 1. Build the fat jar (once, needs sbt)

```
sbt scalawiki-wlx/assembly
```

Output: `scalawiki-wlx/target/scala-<Scala version>/scalawiki-wlx-<version>.jar`
(~contains all dependencies). Rebuild it only after changing the code. A Scala
upgrade starts a new `scala-<Scala version>` folder; delete the old one, or the
wrapper scripts stop because they cannot tell which jar is current.

## 2. Run it (no sbt)

Use the wrapper scripts at the repo root — they locate a JDK, find (or, if
missing, build) the jar, set UTF-8 output encoding, and pass every argument
straight through to the CLI.

**Linux / macOS / Git Bash**

```
./run-stats.sh --campaign wlm-ua --year 2024 --regional-stat
```

**Windows**

```
.\run-stats.cmd --campaign wlm-ua --year 2024 --regional-stat
```

`run-stats.cmd` is a thin shim that runs `run-stats.ps1` with
`-ExecutionPolicy Bypass`, so it works no matter the machine's script policy.
To call `run-stats.ps1` directly instead, either run
`powershell -ExecutionPolicy Bypass -File .\run-stats.ps1 ...` or, once,
`Set-ExecutionPolicy -Scope CurrentUser RemoteSigned`.

Or invoke `java` directly:

```
java \
  -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 \
  -jar scalawiki-wlx/target/scala-3.*/scalawiki-wlx-*.jar \
  --campaign wlm-ua --year 2024 --regional-stat
```

No `--add-exports` / `--add-opens` flags are needed — the engine runs on any
JDK 21+ out of the box. Java 21 is the minimum: the classes
are compiled for Java 21 (class file version 65), so an older JVM refuses the
jar with `UnsupportedClassVersionError`.

## Console output and logs

The console stays quiet: it shows a short progress line per stage (fetching
monument lists, fetching images, generating reports, publishing edits) with a
live bar — items done / total, speed, elapsed, ETA — plus any warnings/errors
and the final `=== Publish summary ===`.

The full detail (every API request, every page batch, every wiki edit) goes to a
rolling **`logs/scalawiki.log`** in the working directory (`logs/scalawiki.*.log.gz`
once it rolls). Nothing to configure — it's created on first run.

| flag           | effect                                                                 |
|----------------|-----------------------------------------------------------------------|
| `--verbose`    | echo the per-request INFO logging to the console (it always goes to the file) and record extra DEBUG detail in `logs/scalawiki.log` |
| `--no-progress`| turn off the live bar; progress is still written to `logs/scalawiki.log` as periodic lines. Useful when piping output. |
| `--dry-run`    | build every report but publish nothing: each page edit's text is saved to `dry-run/<host>/<title>.wiki` instead (`/`, `:` etc. in titles become `_`) and uploads are skipped. Wiki reads and the local caches work as usual. |
| `--dry-run-dir DIR` | save `--dry-run` output under `DIR` instead of `dry-run` |
| `--allow-past-year-rating` | let `--fill-lists-rating` run for a `--year` whose rating rules (`rates.<year>` in the campaign config) a later configured year already replaces. Without it such a run stops before fetching anything (exit code 2), so the lists aren't overwritten with outdated points. |

Report text and CSVs are written to **stdout**; the progress bar, the phase
lines and the `=== Publish summary ===` all go to **stderr** — so
`... > report.txt` captures only the report.

The bar is shown when a terminal is attached (even if stdout is redirected). In
CI or when both streams are redirected it degrades to periodic progress lines in
`logs/scalawiki.log`.

## Image CSV cache

By default the stats engine keeps a cache of contest images as CSV
files under a **`csv-cache/`** directory in the working directory. It is the only
cache: what the CSVs don't hold is fetched from the wiki in each run.

```
csv-cache/wlm-ua-2015-images.csv   # one per past contest year
csv-cache/wlm-ua-2026-images.csv   # current year (incrementally synced)
csv-cache/wlm-ua-all-images.csv    # all-time DB's images in no per-year CSV (the all-time DB = per-year images + these), when a year range / rating run needs it
```

* **First run** builds them from the wiki queries.
* **Later runs** read the CSVs directly instead of fetching those files again.
* **The current contest year** is *incrementally synced* on every run: a cheap
  sweep of the category returns each file's id **and its latest revision id +
  timestamp**. New ids have their metadata pulled and appended; ids whose
  revision changed since caching (page edited, file reuploaded — e.g. a monument
  id corrected or an ineligible-submission category added) are re-fetched; ids no
  longer in the category are dropped.
* **Deleted files are kept apart.** Of the ids a complete sweep no longer lists,
  Commons is asked (by page id) which it no longer has: those were deleted, and
  move to `csv-cache/<campaign>-<year>-deleted-images.csv`
  (`<campaign>-all-deleted-images.csv` for the all-images CSV): the image CSV's
  columns plus `deleted_detected`, the date a sync found the file deleted. The
  others only left the category and are dropped. A deleted file the sweep lists
  again (restored, or put back in the category) is taken out of that file. When
  Commons can't be asked, the gone rows are all kept until the next run.
  `--deleted-images` publishes them (see the report flags).
* **Past contest years and the all-images CSV** are frozen (read verbatim) unless
  `--csv-cache-resync` is given, which runs that same new/changed/deleted sweep
  against them. Deleting a CSV still forces a full refetch.
* **A CSV written before a column was added** (e.g. `media_type`) is refetched
  in full and rewritten, past years included, the first time a run reads it.
  Expect the first run after such an upgrade to refetch every year. Years that
  have to be fetched in full are fetched one at a time, so this needs about the
  memory of the largest year, not of all of them.
* **Past contest years are loaded slim** to save memory: only the fields their
  reports, ratings and eligibility checks read (title, author, monument ids,
  sizes, special nominations, media type, EXIF date — or the upload date when
  there is none — and the ineligible/interior categories). URLs, camera, other categories and
  revision ids are left out. They are loaded in full only with
  `--export-images-csv`. `--csv-cache-resync` keeps them slim: a year the sweep
  finds unchanged isn't rewritten, and only a changed year is re-read in full to
  rewrite its CSV, so a resync needs about the memory of a run without it. The
  CSV files themselves always keep every column.
* The CSV carries two extra columns, `last_revid` and `last_revision_ts`. Rows
  written before those columns existed fall back to a per-row timestamp: on a
  resync a change counts only if the live revision post-dates the contest's end
  for that year, so the first resync of an old cache stays cheap.

Flags:

| flag                   | effect                                                            |
|------------------------|------------------------------------------------------------------|
| `--no-csv-cache`       | disable entirely; always fetch/parse from the wiki |
| `--csv-cache-dir DIR`  | use `DIR` instead of `csv-cache`                                  |
| `--csv-cache-refresh`  | ignore existing CSV caches this run and overwrite them            |
| `--csv-cache-resync`   | re-check past years + all-images against the wiki (id+revision sweep); refetch only changed rows, drop deleted |
| `--deleted-images`     | publish `Commons:<contest type> in <country>/Deleted images`: the files of every year of the run (and the other files of the contest template) found deleted on Commons, from the `*-deleted-images.csv` files |
| `--csv-cache-resync-interval DAYS` | with `--csv-cache-resync`: skip it when the last completed resync was less than DAYS days ago (its date is kept in `csv-cache/<campaign>-resync.date`); for a daily cron job that should re-check past years weekly |

`--images-from-csv DIR` still works as before (strict: the per-year files must
already exist in `DIR`; `--csv-cache-resync` does not touch them).

## Monument list cache

The monument lists are cached the same way, one CSV per campaign:

```
csv-cache/wlm-ua-monuments.csv     # every parsed monument + its source page's last revision
```

* **First run** fetches and parses every list page from the wiki (the long pole
  of a cold run), then writes the CSV plus one cheap revision sweep to tag each
  page.
* **Later runs** do only the sweep — an `embeddedin` id + revision query with no
  page content — diff it against the CSV, refetch and re-parse just the list
  pages whose revision changed, drop the ones the sweep confirms are gone, and
  reuse the rest. A run where nothing changed is a few seconds.
* A short/failed sweep never wipes the cache: deletions are acted on only when
  the sweep still covers most of the cached pages; any sync error falls back to
  a full refetch.

| flag                       | effect                                                              |
|----------------------------|-------------------------------------------------------------------|
| `--no-csv-cache`           | also disables this cache (shared toggle)                            |
| `--monument-cache-refresh` | ignore the cached lists this run: refetch every list page and overwrite the CSV (`--csv-cache-refresh` does this too) |

## Script environment variables

| var         | meaning                                                        |
|-------------|---------------------------------------------------------------|
| `JAVA_HOME` | JDK to use (must be 21+); otherwise `java` from `PATH`         |
| `SW_JAR`    | explicit path to the fat jar (skips autodiscovery and build)  |
| `JAVA_OPTS` | extra JVM options, e.g. `JAVA_OPTS="-Xmx6g"`                   |

## Memory

Every run ends with a line like

```
Memory: heap peak 2860 MB, max after GC 2587 MB, limit 4060 MB (committed 3588 MB); GC: 94 collections, 6.1 s, process peak RSS 3900 MB
```

* **heap peak** — highest heap use seen (just before a garbage collection).
* **max after GC** — most memory still in use right after a collection: an upper
  bound on what the run really needs. Size `-Xmx` from this plus headroom.
* **limit / committed** — the heap cap and what the JVM actually reserved.
* **process peak RSS** — whole-process peak (heap + JVM overhead, typically
  +350–400 MB); Linux only.

Set `-Xmx` explicitly on a server (`JAVA_OPTS="-Xmx3g"`): by default the JVM
takes only ¼ of physical RAM, which on a small machine can be too little. The
run scripts add `-XX:+UseStringDeduplication`; it only takes effect with the G1
collector, which the JVM picks by default except on machines with fewer than 2
CPUs or under ~1.8 GB of RAM — add `-XX:+UseG1GC` there.

To see where memory and time go in detail, `scripts/profiling/mem-profile.ps1`
(Windows) runs a `--dry-run` under Java Flight Recorder and saves a GC log,
class histograms and process memory samples to `profiling-out/`;
`run-jdk-matrix.ps1` repeats it with and without string deduplication per JDK.
The `.jsh` scripts there (run with `jshell`) break the image CSV cache down by
field. Each script's header explains its options.

## Exit behaviour and publishing

The stats engine now **waits for every wiki edit/upload to finish and then
exits**. On completion it prints a `Publish summary`:

* `OK (N wiki writes)` — every report step ran and every edit landed.
* `INCOMPLETE` — lists the report steps that threw and the wiki writes that
  failed, and the process exits with a non-zero status. One failing report no
  longer aborts the rest, and one list page that could not be filled not the
  other pages. The run waits for its writes at most 3 hours after the last
  report; those that have not ended by then are named as failed, and are lost.
  An upload that the wiki answers with a warning (a file of that name exists,
  say) is not published and counts as errored.

Wiki writes wait in a queue, which hands over 4 at once
(`JAVA_OPTS="-Dscalawiki.write.maxConcurrent=8"` changes that); the writes of one
wiki are sent one after another, with at most 2 requests (reads and writes) in
flight per wiki. `SCALAWIKI_WRITE_INTERVAL=2` in the environment adds a pause of
2 seconds between the writes of a wiki; by default there is none.

A request that the wiki refuses because it is busy (`maxlag`, `ratelimited`, HTTP
429) is sent again, up to 10 attempts with growing pauses, and each retry is a line in
`logs/scalawiki.log`. An edit or an upload whose outcome is unknown (a lost answer,
HTTP 503) is not sent again and counts as errored: it may be saved.

## Common invocations

```
# see all options
./run-stats.sh --help

# regional statistics table for one year
./run-stats.sh -c wlm-ua -y 2024 --regional-stat

# galleries
./run-stats.sh -c wlm-ua -y 2024 --gallery --regional-gallery

# fill the rating (бали) field in monument lists over a year range
# (note: the start-year flag is --start-year / -s, not --start; --year must be the
# year whose rates apply - an older year is refused unless --allow-past-year-rating)
./run-stats.sh -c wlm-ua --start-year 2012 --year 2026 --fill-lists-rating

# Wiki Loves Earth
./run-stats.sh -c wle-ua -y 2025 --regional-stat
```

## Running daily on a server

`scripts/server/wlx-daily.sh` is a cron wrapper that publishes every WLM Ukraine
report kept up to date in one run: regional statistics (with the hromada
breakdown), special nominations, RecentlyTaken, objects pictured by uploader,
most photographed objects, and the bad / missing ids pages of every year.
The daily job syncs the current year on every run. Historical resync runs
separately through `scripts/server/wlx-resync.sh`, using `--resync-only`:
it updates caches but skips all reports and wiki writes. Its failure leaves the
daily publisher able to use existing historical data. Before October the daily job
reports on the previous year's contest. It runs one job at a time (`flock`),
lets the kernel kill it first if memory runs out, keeps a dated log under
`logs/`, and prints only on failure, so cron's mail reports just the failures.

Setup, in a directory of its own (e.g. `~/scalawiki`):

```
scalawiki/
  run-stats.sh          # from the repo root
  wlx-daily.sh          # from scripts/server
  wlx-resync.sh         # from scripts/server, separate cache-only maintenance
  scalawiki-wlx.jar     # sbt scalawiki-wlx/assembly, renamed
  secrets.env           # SCALAWIKI_LOGIN=<bot account>@<bot password name>
                        # SCALAWIKI_PASSWORD=<bot password>      (chmod 600)
                        # SCALAWIKI_USER_AGENT="<Bot>/1.0 (<contact page or email>)"
                        #   required on Wikimedia wikis: the bot's name and the
                        #   operator's contact (Wikimedia User-Agent policy); the
                        #   default names only the project page
  csv-cache/            # optional: copy csv-cache/wlm-UA-*.csv from a machine
                        # that has them, to skip the first full fetch
```

**Upgrading a server** from a jar built before `SCALAWIKI_USER_AGENT` existed: add it to
`secrets.env` before the new jar's first run. The old jar's default User-Agent carried a
contact; the new default names only the project page, so without the variable the bot
sends no operator contact.

A jar without the request cache neither writes `http-cache/` nor prunes it (`wlx-daily.sh`
no longer does): the server's operator can delete the folder once the new jar is deployed.

Use a bot password (`Special:BotPasswords`) made for the server alone, with only
the edit grants, so it can be revoked without touching other setups. Try it with
`./wlx-daily.sh --dry-run` (output under `dry-run/`), then add to `crontab -e`:

```
MAILTO=you@example.org
# cron uses the server's zone: on a Europe/Berlin server 23:00 = 00:00 Kyiv
0 23 * * * $HOME/scalawiki/wlx-daily.sh
# Historical cache maintenance, Mondays at 04:00 Kyiv (03:00 Berlin)
0 3 * * 1 $HOME/scalawiki/wlx-resync.sh
```

The script itself runs on Kyiv time (`TZ=Europe/Kyiv`), so the contest year,
the weekly resync date and the log names follow Kyiv's calendar day.

Both scripts share `wlx-daily.lock` and must not overlap. Maintenance logs have
unique `logs/resync-<date>-<time>.txt` names. To retry a failed maintenance run,
run `./wlx-resync.sh`; successful years are reused on the next attempt. An
incomplete sweep or missing refetched images produces a nonzero maintenance
exit and does not advance `<campaign>-resync.date`. Cached rows are preserved
when deletions cannot be trusted, and failed refetches keep their old revisions.

Image metadata queries share a two-batch concurrency limit across query
instances. Network-backed year builds run one at a time; historical images stay
slim after their full CSV is written. Image and monument CSVs and resync dates
are written to a temporary file in the same directory and replaced atomically
only after the write closes successfully. A failed write leaves the old file
intact (atomic replacement is required from the cache filesystem).

Before deploying a new jar, test cache maintenance against a copy of the cache:
`./wlx-resync.sh --csv-cache-dir /path/to/cache-copy`. `--dry-run` prevents wiki
writes but still updates local caches, so it does not replace using a cache copy.

`JAVA_OPTS` defaults to `-Xmx1g` there (about 1.5 GB of RAM for the process),
and the JVM exits on an `OutOfMemoryError` so the run fails visibly. Check the
`Memory:` line in the log: if "max after GC" comes close to the limit, raise it
in the crontab line, e.g. `JAVA_OPTS=-Xmx1500m $HOME/scalawiki/wlx-daily.sh`.

## Comparing two builds

Before a new jar replaces the server's, `scripts/compare/compare-runs.sh` runs
the old and the new jar the way the server does and reports what changed: the
dry-run output, the caches, the time, the memory and the API requests.

```
scripts/compare/compare-runs.sh --old old.jar --new new.jar \
  --cache /path/to/csv-cache-copy --out /path/to/compare-out \
  [--scenarios cached,resync,fresh,wle] [--wle-year 2025] [--allow-extra uk.wikipedia.org=1] \
  [--http-cache /path/to/http-cache-copy] [--cache-removed] \
  [--old-java /path/to/jdk] [--new-java /path/to/jdk] [--old-run-stats /path/to/run-stats.sh]
```

`--old-java` and `--new-java` run a side on a JDK of its own (to measure a JDK
upgrade, or to compare jars built for different Java versions): every run of
that side, the warm-up included, gets that `JAVA_HOME`. A side without the
option runs with `JAVA_HOME` unset, on the `java` from `PATH`. A directory
without an executable `bin/java` stops the script before any run (exit status
2). The report names each side's Java.

`--old-run-stats` gives the old side's runs, the warm-up included, another
`run-stats.sh` (the default is the repository's, which needs Java 21+). An older
jar on an older JDK needs the launcher of its release, such as for 0.7.0 on
Java 17: `git show 0.7.0:run-stats.sh > run-stats-0.7.0.sh`. A value that is not
a file stops the script before any run (exit status 2).

Each run gets a fresh folder `{out}/{scenario}/{old|new}-{n}/` with copies of
`wlx-daily.sh`, `wlx-resync.sh` and `run-stats.sh`, its own copy of `--cache`
(the original is never touched), and after the run its `dry-run/`, `logs/`,
`time.txt` (`/usr/bin/time -v`) and `exit.txt`. Runs go one after another,
never two at once.

The `cached` and `resync` runs also start from a request cache, `http-cache/`,
as a server's runs with a jar up to `0.8.0-M1` find the one earlier runs left
(later jars neither read nor write it): each run gets its own copy
of `--http-cache`, a copy of the server's, or without it a copy of what one
unmeasured warm-up run per jar (`{out}/warm/{old|new}-1/`, the daily command)
left; a warm-up run that fails (or runs out of memory) fails the `cached` and
`resync` scenarios, with no numbers. The `fresh` and `wle` runs start without one.

The scenarios (all four by default):

| scenario | command | runs |
|----------|---------|------|
| `cached` | `wlx-daily.sh --dry-run` on a copy of the cache (the daily case) | three per jar, old and new alternating; the median of each metric is compared |
| `resync` | `wlx-resync.sh --dry-run` on a copy of the cache (the weekly case) | one per jar |
| `fresh`  | `wlx-daily.sh --dry-run` on an empty `csv-cache/`: every year since 2012 is fetched from Commons, which **takes hours** | one per jar, old then new |
| `wle`    | `run-stats.sh --campaign wle-ua --year {wle-year} --regional-stat --authors-stat --special-nominations --dry-run --no-progress` (`--wle-year` defaults to last year) | one per jar |

The runs are **anonymous and publish nothing**: the script unsets
`SCALAWIKI_LOGIN` and `SCALAWIKI_PASSWORD` (and mediawiki4s's
`MEDIAWIKI4S_BOT_USER` and `MEDIAWIKI4S_BOT_PASSWORD`) and every command has
`--dry-run`.
They use the server's JVM options: `-Xmx1g -XX:+ExitOnOutOfMemoryError` plus
`run-stats.sh`'s string deduplication, headless and UTF-8 flags.

`{out}/report.md` has, per scenario, the `diff -r` of the first old and new
runs' `dry-run/` and `csv-cache/` (expected differences: edits made on the wikis
between the runs; any other is explained before the jar is deployed) and a table
of old, new and change, from `scripts/compare/summarize.py`, which can also be
run on its own over run folders (`--scenario {name} --old {dir}... --new {dir}...`):

* wall time and maximum RSS from `time.txt`;
* wlx's `Memory:` line (heap peak, max after GC, GC count and time);
* each progress phase's time from the `DONE  {label} ({secs}s)` lines of
  `logs/scalawiki.log`;
* the API requests per wiki, the `{host} GET url:` and `{host} POST equivalent
  to:` lines of `logs/scalawiki.log`;
* the request cache's hits per wiki, its `cached {host} POST equivalent to:`
  lines: they sent nothing, so they are not requests, and they are reported,
  not budgeted.

Budgets: max after GC and maximum RSS at most 5 % above the old jar
(`--memory-budget`), wall time and each phase at most 10 % above
(`--time-budget`), and no more API requests per wiki than before, except those
`--allow-extra {host}={n}` names, and, with `--cache-removed` (a new jar without
the request cache), the old jar's cache hits at that wiki. A difference under 1 s or 10 MB is never over
budget. A run that exited non-zero, ran out of memory or wrote no `Memory:`
line is reported as failed, never as numbers. Exit status: 0 within budget,
1 if a run failed, 2 if over budget or for a bad `--old-java`, `--new-java` or
`--old-run-stats` (64 for another wrong command line).

The unit tests (`python3 -I -m unittest discover -s scripts/compare -p
'test_*.py'`) need no java and no network: they read the sample run folders in
`scripts/compare/fixtures/` and run `compare-runs.sh` with a stand-in for
`run-stats.sh` (`COMPARE_RUN_STATS_OVERRIDE`, for the tests only).

## Cyrillic prints as `?` on Windows

Two things have to speak UTF-8: the JVM's stdout and the console.

* **JVM** — `run-stats.ps1` / `run-stats.sh` now pass `-Dfile.encoding=UTF-8`
  (plus the `stdout`/`stderr` variants for JDK 18+), and `.jvmopts` does the same
  for plain `sbt` runs. This alone removes the literal `?` characters (they come
  from the JVM's default `Cp1252` encoder dropping every non-Latin glyph).
* **Console** — the script also sets PowerShell's `[Console]::OutputEncoding` to
  UTF-8. If you run `java` by hand from `cmd.exe`, first do `chcp 65001`; in a raw
  PowerShell session, `[Console]::OutputEncoding = [Text.UTF8Encoding]::new()`.
  Use a TrueType console font (Consolas, Cascadia Mono) — the legacy raster font
  has no Cyrillic glyphs and shows boxes.

Config files (`wlm_ua.conf`, `wle_ua.conf`, KOATUU/KATOTTH data, etc.) are
bundled inside the jar. Output `*.wiki` / `*.png` files and the `csv-cache/`
directory are written to the current working directory, so run
from wherever you want the artifacts to land.
