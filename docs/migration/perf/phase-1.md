# Phase 1: 0.7.0 on JDK 17 against Scala 3.9 on JDK 21

The performance and acceptance check of phase 1
([the design](../../superpowers/specs/2026-12-18-mediawiki4s-migration-design.md),
"Acceptance check" and "Performance check"): the `0.7.0` release (Scala 2.13) on JDK 17 with its own
`run-stats.sh`, against `master` at `8a8eef6d` (Scala 3.9.0, specs2 5) on JDK 21, run back to back on
copies of the server's `csv-cache/` and `http-cache/` with `scripts/compare/compare-runs.sh`.
Dry runs, anonymous. The baseline of the 2.13 line is [phase-0.md](phase-0.md).

| side | jar | sha256 | Java |
|---|---|---|---|
| old | `0.7.0.jar` | `6cd4c9879ec4c12d326eb531f21299e27c78d5dbb39d55fb8f09b17caf20843e` | 17.0.21.1 |
| new | `0.8.0-pre-8a8eef6d.jar` (`sbt clean scalawiki-wlx/assembly` at `8a8eef6d`) | `8d26c2c606cbbbfb84b016c8f9cd7f74d317324f9b395a643b840394961c8540` | 21.0.13.1 |

Each side's measured `java` also got `-Xlog:gc*` (a GC log, for the memory figures below).

## Scope: what was and was not run

- **cached** (three runs per side) and **resync** (one per side) ran to the end; every run exited 0.
- **fresh** and **wle were not run in this check.** The comparison was stopped on the owner's
  instruction while the old side's `fresh` run was still going, so there are no numbers for either.
  They are to be run separately later, in a quiet window. The first week of the server's daily runs
  with the new jar is part of that check too.
- The script's report step had completed for the two finished scenarios; the sections below are its
  output.

## Findings

- **cached** (the daily run): the dry-run pages and the caches are the same, and so are the
  requests. One phase is over budget, "Generating reports", 40.9 s to 45.5 s (+11.2 %). **The owner
  accepted the +11.2 %** ("+10 % is good enough"). In this write-up's own view the difference is
  likely noise under this load. It was not measured again. The single runs show the spread: old
  40.9, 38.1 and 50.5 s; new 39.1, 45.5 and 106.2 s (the third pair ran while the load rose to 27).
- **resync** (the weekly run): **max after GC is over budget, 759 to 917 MB (+20.8 %), and is not
  explained in full** (below). Time and max RSS are within budget and lower on the new side, and the
  requests are the same. Six CSVs differ, all from edits made on the wikis during the runs (below).

### Machine load

The machine was shared with other work. 1-minute load on 12 CPUs, sampled every 30 s, the measured
run included:

| scenario | time (UTC) | median | maximum |
|---|---|---|---|
| cached | 11:34–11:50 | 8.6 | 26.7 |
| resync | 11:50–12:58 | 9.0 | 28.4 |
| resync, old run | 11:50–12:27 | 7.4 | 28.4 |
| resync, new run | 12:27–12:58 | 10.9 | 16.2 |

The run started at a load of 2.9. Time figures from this check are weak evidence in either direction.

### Memory after collections

On JDK 21 the `0.7.0` jar's "max after GC" would include G1's remark and cleanup pauses, and the new
jar's leaves them out (#750). Here the old side ran on JDK 17, which does not report those pauses, so
both printed figures should already be measured the same way. Recomputed from the GC logs (largest
heap after a young, mixed or full collection, MB, limit 1024):

| run | old, JDK 17 | new, JDK 21 | new: remark/cleanup, not counted | new: evacuation failures |
|---|---|---|---|---|
| cached 1 | 592 | 570 | 777 | 0 |
| cached 2 | 589 | 568 | 903 | 0 |
| cached 3 | 587 | 767 | 969 | 2 |
| resync | 759 | 916 | 965 | 15 |

The recomputed values match what the jars printed within 1 MB. There were no full collections.

**What the resync GC logs show.** The rise in resync is real, and it is not confined to the end of
the run: the new side was under heap pressure repeatedly, the old side was not. All figures are the
heap after young collections.

- The new side reached 840-845 MB about 753 s into its 1876 s run (about 12.5 minutes). Between 600
  and 900 s the old side's maximum was 519 MB.
- With the last 200 s of each run left out, the maxima are 663 MB (old) and 845 MB (new). The new
  side's figure without its final burst is still over budget against the old side's whole-run 759 MB
  (+11 %).
- The new side had 21 young pauses above 760 MB, from 753 s to 1867 s, and 15 evacuation failures
  spread from 343 s to 1856 s. The old side had none of either.
- The highest value, 916 MB, came in the final burst of allocation. The mixed collections that
  followed, within about 20 s, took the new side down to 649 MB (the old side: 455 MB). So at least
  part of the 916 MB was collectable, but these logs do not say how much of the peaks was live data.

**How much is the JDK and how much is Scala 3 is not determined for resync.** The JDK 21 pull request
(#750) did not measure this scenario, and no control run was made here. The control is a `resync`
with both jars on JDK 21; it belongs with the later `fresh` and `wle` run. Until then: after
collections the peak leaves about 100 MB of the 1 GB heap free, but before collections the new side
reached 1001 MB and failed evacuations.

By the design ("A run over budget is explained or fixed before the phase is deployed",
"Performance check" in [the design](../../superpowers/specs/2026-12-18-mediawiki4s-migration-design.md)),
this open result holds deployment unless the owner decides otherwise.

### The JDK's share and Scala 3's

The "JDK 21 alone" comparison of the JDK 21 pull request (#750) ran the `0.7.0` jar on both JDKs,
earlier the same day. Against it, for `cached`:

| metric | JDK alone: 0.7.0 on 17 to 0.7.0 on 21 | whole phase: 0.7.0 on 17 to 3.9 on 21 |
|---|---|---|
| wall time | 138.8 to 142.7 s (+2.8 %) | 136.2 to 146.9 s (+7.9 %) |
| max RSS | 1481 to 1457 MB (-1.6 %) | 1530 to 1432 MB (-6.4 %) |
| max after GC, young/mixed/full from GC logs | 573 to 807 MB (+41 %) | 589 to 570 MB (-3 %) |
| phase: Generating reports | 34.8 to 36.7 s (+5.5 %) | 40.9 to 45.5 s (+11.2 %) |

The two comparisons ran under different loads, so a difference between the columns is not by itself
Scala 3's share. In particular the +41 % that JDK 21 alone showed did not appear in the median here,
though one of the three new runs reached 767 MB. The JDK 21 pull request (#750) found that JDK 21's
G1 holds more old-generation garbage between marking cycles; the resync peak may be the same effect,
but that is not shown. The `wle` figures of #750 have no counterpart until `wle` is run.

### Differences in the caches

`cached` has none. In `resync`, six CSVs differ; `dry-run/` is absent on both sides. No rows were
added or removed. The old run lasted from 11:50:49 to 12:27:01 UTC, the new one from 12:27:01 to
12:58:18 UTC.

- **Images** (14 rows in the 2022, 2023, 2024, 2026 and all-images files): only `last_revid` and
  `last_revision_ts` differ. Every new revision (1323799925 to 1323806489) is dated between 12:32:52
  and 12:43:29 UTC on 2026-12-24, during the new run.
- **Monuments** (155 rows): all from one list page, "Вікіпедія:Вікі любить пам'ятки/Чернігівська
  область/Новгород-Сіверський район/Коропська громада". The old run read revision 49428935
  (2026-12-23T12:54:53Z); the new one read 49448813, saved at 11:53:55 UTC, after the old run had
  fetched the changed lists (11:51:17 to 11:51:24 UTC). Columns: `page_revid` and `page_ts`, and in
  10 rows also `other_params`.

## The report as `compare-runs.sh` wrote it (only its scenarios line annotated)

- old: `0.7.0.jar` (sha256 6cd4c9879ec4)
- new: `0.8.0-pre-8a8eef6d.jar` (sha256 8d26c2c606cb)
- scenarios asked for: cached resync fresh wle (wle year 2025); fresh and wle not run
- started: 2026-12-24 11:34 UTC, on Linux 6.8.0-155-generic x86_64, 12 CPUs
- old java: openjdk version "17.0.21.1" 2026-11-17
- new java: openjdk version "21.0.13.1" 2026-11-17
- old run-stats.sh: `run-stats-0.7.0.sh` (sha256 e1ca28431cdb)
- JVM options: -Xmx1g -XX:+ExitOnOutOfMemoryError, and run-stats.sh's own

Request cache: each cached and resync run starts from a copy of the given http-cache/.

### cached

Old: 3 run(s), new: 3 run(s); the median of each metric. Budgets: memory +5 %, time +10 %.

| metric | old | new | change | verdict |
|---|---|---|---|---|
| wall time | 136.2 s | 146.9 s | +7.9 % | ok |
| max RSS | 1530 MB | 1432 MB | -6.4 % | ok |
| max after GC | 589 MB | 571 MB | -3.1 % | ok |
| heap peak | 944 MB | 950 MB | +0.6 % | not budgeted |
| process peak RSS (wlx) | 1531 MB | 1432 MB | -6.5 % | not budgeted |
| GC collections | 152 | 159 | +4.6 % | not budgeted |
| GC time | 2.1 s | 2.9 s | +38.1 % | not budgeted |
| phase: Checking monument lists | 4.2 s | 4.2 s | +0.0 % | ok |
| phase: Fetching changed monument lists | 3.3 s | 2.9 s | -12.1 % | ok |
| phase: Fetching images 2012-2026 | 72.1 s | 76.0 s | +5.4 % | ok |
| phase: Parsing monument lists | 5.8 s | 5.2 s | -10.3 % | ok |
| phase: Generating reports | 40.9 s | 45.5 s | +11.2 % | **over budget** |
| phase: Saving dry-run output | 3.0 s | 3.0 s | +0.0 % | ok |
| requests to uk.wikipedia.org | 32 | 32 | +0 | ok |
| requests to commons.wikimedia.org | 96 | 96 | +0 | ok |

**Over budget:** phase: Generating reports.

#### Differences between old-1 and new-1

- dry-run/: no differences
- csv-cache/: no differences

### resync

Old: 1 run(s), new: 1 run(s); one run each. Budgets: memory +5 %, time +10 %.

| metric | old | new | change | verdict |
|---|---|---|---|---|
| wall time | 2172.2 s | 1876.6 s | -13.6 % | ok |
| max RSS | 1542 MB | 1463 MB | -5.1 % | ok |
| max after GC | 759 MB | 917 MB | +20.8 % | **over budget** |
| heap peak | 913 MB | 1001 MB | +9.6 % | not budgeted |
| process peak RSS (wlx) | 1542 MB | 1463 MB | -5.1 % | not budgeted |
| GC collections | 429 | 301 | -29.8 % | not budgeted |
| GC time | 10.4 s | 10.4 s | +0.0 % | not budgeted |
| phase: Checking monument lists | 5.6 s | 4.9 s | -12.5 % | ok |
| phase: Fetching changed monument lists | 6.4 s | 4.0 s | -37.5 % | ok |
| phase: Fetching images 2012-2026 | 1112.2 s | 1052.9 s | -5.3 % | ok |
| requests to uk.wikipedia.org | 8 | 8 | +0 | ok |
| requests to commons.wikimedia.org | 2539 | 2539 | +0 | ok |
| cache hits at uk.wikipedia.org | 3 | 3 | +0 | not budgeted |

**Over budget:** max after GC.

#### Differences between old-1 and new-1

- dry-run/: absent on both sides
- csv-cache/: 6 file(s) differ

```text
Files old-1/csv-cache/wlm-UA-2022-images.csv and new-1/csv-cache/wlm-UA-2022-images.csv differ
Files old-1/csv-cache/wlm-UA-2023-images.csv and new-1/csv-cache/wlm-UA-2023-images.csv differ
Files old-1/csv-cache/wlm-UA-2024-images.csv and new-1/csv-cache/wlm-UA-2024-images.csv differ
Files old-1/csv-cache/wlm-UA-2026-images.csv and new-1/csv-cache/wlm-UA-2026-images.csv differ
Files old-1/csv-cache/wlm-UA-all-images.csv and new-1/csv-cache/wlm-UA-all-images.csv differ
Files old-1/csv-cache/wlm-UA-monuments.csv and new-1/csv-cache/wlm-UA-monuments.csv differ
```
