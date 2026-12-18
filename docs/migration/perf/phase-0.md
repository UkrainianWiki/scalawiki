# Phase 0: the baseline of the 2.13 line

The performance and acceptance check of phase 0 ([the design](../../superpowers/specs/2026-12-18-mediawiki4s-migration-design.md),
"Acceptance check" and "Performance check"): the jar the server ran (`daily-server-run`,
`d568c97e`) against `master` at `0d82c616` (Java 17, the anonymous tests, publishing from tags),
both built with `sbt scalawiki-wlx/assembly` on JDK 17 and run back to back on copies of the
server's `csv-cache/` (WLM Ukraine; last resynced 2026-12-14) and `http-cache/`, with
`scripts/compare/compare-runs.sh --scenarios cached,resync,wle` (the version of #743, which
adds the request cache). Dry runs, anonymous. This is the baseline phase 1 is compared against.

## Findings

- **cached** (the daily run, median of three): within budget; the dry-run pages and the caches
  are the same. The daily run reads no request cache (no hits, no entries written).
- **resync** (the weekly run): within every time and memory budget. Over budget by one request
  to Commons, and four CSVs differ: 68 rows of the same titles differ only in `last_revid` and
  `last_revision_ts` (one also in `categories`), every one a revision made on Commons between
  13:01 and 13:34 UTC, after the old run had started (12:57 UTC) and while the new one ran. The
  new run saw those edits and fetched the changed files: the extra request. Edits between the
  runs, as the acceptance check expects; no difference of the builds.
- **wle** (WLE Ukraine 2025): within budget, no differences. The new jar's 22 % shorter time
  is the live wiki's, one run each.
- **fresh** (every year from an empty `csv-cache/`, hours of requests) is not in this report
  yet: it is the owner's call whether it runs for phase 0 or only in phase 1, against the
  same two jars.

How to read the tables:

- The design's memory budget for the process peak RSS is applied to `max RSS`, the process's
  maximum resident set size as `/usr/bin/time -v` measures it from outside; wlx's own reading of
  it (`process peak RSS (wlx)`, from its `Memory:` line) is shown beside it, not budgeted twice.
  Both are within 5 % in every scenario.
- A difference under 1 s of time or 10 MB of memory is never over budget, whatever its
  percentage (noise on small values; `summarize.py`, RUNNING.md). Here that applies to one row:
  "Checking monument lists" in the cached runs, 4.1 s to 4.7 s (+14.6 %, +0.6 s); in the resync
  runs the same phase took 4.7 s and 5.0 s.

The report as `compare-runs.sh` wrote it:

- old: `baseline-d568c97e.jar` (sha256 d75cf0d9f184)
- new: `master-0d82c616.jar` (sha256 e85958205b6f)
- scenarios: cached resync wle (wle year 2025)
- started: 2026-12-18 12:44 UTC, on Linux 6.8.0-155-generic x86_64, 12 CPUs
- java: openjdk version "17.0.21.1" 2026-11-17
- JVM options: -Xmx1g -XX:+ExitOnOutOfMemoryError, and run-stats.sh's own

Request cache: each cached and resync run starts from a copy of the given http-cache/.

### cached

Old: 3 run(s), new: 3 run(s); the median of each metric. Budgets: memory +5 %, time +10 %.

| metric | old | new | change | verdict |
|---|---|---|---|---|
| wall time | 133.3 s | 130.2 s | -2.3 % | ok |
| max RSS | 1455 MB | 1478 MB | +1.6 % | ok |
| max after GC | 582 MB | 588 MB | +1.0 % | ok |
| heap peak | 999 MB | 939 MB | -6.0 % | not budgeted |
| process peak RSS (wlx) | 1454 MB | 1478 MB | +1.7 % | not budgeted |
| GC collections | 154 | 151 | -1.9 % | not budgeted |
| GC time | 1.7 s | 2.0 s | +17.6 % | not budgeted |
| phase: Checking monument lists | 4.1 s | 4.7 s | +14.6 % | ok |
| phase: Fetching changed monument lists | 0.9 s | 0.9 s | +0.0 % | ok |
| phase: Fetching images 2012-2026 | 64.0 s | 65.9 s | +3.0 % | ok |
| phase: Parsing monument lists | 6.4 s | 6.2 s | -3.1 % | ok |
| phase: Generating reports | 45.3 s | 40.9 s | -9.7 % | ok |
| phase: Saving dry-run output | 3.0 s | 3.0 s | +0.0 % | ok |
| requests to uk.wikipedia.org | 32 | 32 | +0 | ok |
| requests to commons.wikimedia.org | 83 | 83 | +0 | ok |

**Within budget.**

#### Differences between old-1 and new-1

- dry-run/: no differences
- csv-cache/: no differences

### resync

Old: 1 run(s), new: 1 run(s); one run each. Budgets: memory +5 %, time +10 %.

| metric | old | new | change | verdict |
|---|---|---|---|---|
| wall time | 1730.2 s | 1729.0 s | -0.1 % | ok |
| max RSS | 1544 MB | 1508 MB | -2.3 % | ok |
| max after GC | 775 MB | 754 MB | -2.7 % | ok |
| heap peak | 914 MB | 926 MB | +1.3 % | not budgeted |
| process peak RSS (wlx) | 1543 MB | 1507 MB | -2.3 % | not budgeted |
| GC collections | 337 | 379 | +12.5 % | not budgeted |
| GC time | 5.8 s | 8.4 s | +44.8 % | not budgeted |
| phase: Checking monument lists | 4.7 s | 5.0 s | +6.4 % | ok |
| phase: Fetching changed monument lists | 1.2 s | 0.9 s | -25.0 % | ok |
| phase: Fetching images 2012-2026 | 917.2 s | 889.9 s | -3.0 % | ok |
| requests to uk.wikipedia.org | 8 | 8 | +0 | ok |
| requests to commons.wikimedia.org | 2151 | 2152 | +1 | **over budget** |
| cache hits at uk.wikipedia.org | 3 | 3 | +0 | not budgeted |

**Over budget:** requests to commons.wikimedia.org.

#### Differences between old-1 and new-1

- dry-run/: absent on both sides
- csv-cache/: 4 file(s) differ

```text
Files old-1/csv-cache/wlm-UA-2014-images.csv and new-1/csv-cache/wlm-UA-2014-images.csv differ
Files old-1/csv-cache/wlm-UA-2019-images.csv and new-1/csv-cache/wlm-UA-2019-images.csv differ
Files old-1/csv-cache/wlm-UA-2026-images.csv and new-1/csv-cache/wlm-UA-2026-images.csv differ
Files old-1/csv-cache/wlm-UA-all-images.csv and new-1/csv-cache/wlm-UA-all-images.csv differ
```


### wle

Old: 1 run(s), new: 1 run(s); one run each. Budgets: memory +5 %, time +10 %.

| metric | old | new | change | verdict |
|---|---|---|---|---|
| wall time | 213.2 s | 165.2 s | -22.5 % | ok |
| max RSS | 986 MB | 968 MB | -1.8 % | ok |
| max after GC | 294 MB | 287 MB | -2.4 % | ok |
| heap peak | 532 MB | 560 MB | +5.3 % | not budgeted |
| process peak RSS (wlx) | 985 MB | 968 MB | -1.7 % | not budgeted |
| GC collections | 67 | 82 | +22.4 % | not budgeted |
| GC time | 0.6 s | 0.5 s | -16.7 % | not budgeted |
| phase: Parsing monument lists | 3.8 s | 2.9 s | -23.7 % | ok |
| phase: Fetching monument lists | 8.4 s | 6.0 s | -28.6 % | ok |
| phase: Fetching images 2025 | 191.0 s | 147.8 s | -22.6 % | ok |
| phase: Generating reports | 5.8 s | 4.6 s | -20.7 % | ok |
| phase: Saving dry-run output | 3.0 s | 3.0 s | +0.0 % | ok |
| requests to uk.wikipedia.org | 8 | 8 | +0 | ok |
| requests to commons.wikimedia.org | 153 | 153 | +0 | ok |

**Within budget.**

#### Differences between old-1 and new-1

- dry-run/: no differences
- csv-cache/: no differences

