#!/usr/bin/env python3
"""Compare the run folders of two wlx builds for one scenario.

    python3 -I scripts/compare/summarize.py --scenario {name} --old {dir}... --new {dir}...
        [--warm {dir}...] [--allow-extra {host}={n}]... [--cache-removed]
        [--memory-budget 5] [--time-budget 10]

Writes one markdown section to stdout and exits 0 when the new build is within budget,
1 when any run failed (so no numbers are compared), 2 when a metric is over budget.

A run folder (see compare-runs.sh) holds:
  exit.txt   the run's exit status;
  time.txt   the output of /usr/bin/time -v: wall time and maximum resident set size;
  logs/      the run's console output (daily-*.txt, resync-*.txt, ...) and the app log
             logs/scalawiki.log (with its rolled scalawiki.*.log.gz), from which come
             wlx's "Memory:" line (MemoryStats.report), the phase times
             ("DONE  {label} ({secs}s)", Progress.emitDone) and the API requests per host
             ("{host} GET url:" and "{host} POST equivalent to:", MwBotImpl), and the
             hits of the request cache per host ("cached {host} POST equivalent to:",
             CachedBot), which sent nothing.

A run that exited non-zero, ran out of memory or has no "Memory:" line is failed and never
reported as numbers. --warm names the unmeasured warm-up runs the measured ones started from
(their request cache): a failed warm-up run fails the scenario the same way. Budgets: max after GC and maximum RSS at most --memory-budget % above
the old build, wall time and every phase at most --time-budget % above, API requests per
host at most the old count plus --allow-extra (and, with --cache-removed, for a new build
without the request cache, plus the old build's cache hits at that host; cache hits are
reported, never budgeted). A difference under 1 s of time or 10 MB of
memory is never over budget (noise on tiny values). The median of several runs is compared,
metric by metric. Standard library only.
"""

import argparse
import dataclasses
import gzip
import os
import re
import statistics
import sys

# A difference this small is never over budget, whatever its percentage.
TIME_FLOOR_S = 1.0
MEMORY_FLOOR_MB = 10

OOM_MARKER = "java.lang.OutOfMemoryError"

WALL_RE = re.compile(r"Elapsed \(wall clock\) time \(h:mm:ss or m:ss\): (\S+)")
RSS_RE = re.compile(r"Maximum resident set size \(kbytes\): (\d+)")
MEMORY_RE = re.compile(
    r"Memory: heap peak (\d+) MB, max after GC (\d+) MB, limit (\d+) MB "
    r"\(committed (\d+) MB\); GC: (\d+) collections, (\d+(?:[.,]\d+)?) s"
    r"(?:, process peak RSS (\d+) MB)?"
)
DONE_RE = re.compile(r" - DONE  (.+) \((\d+(?:[.,]\d+)?)s\)\s*$")
# The logback pattern ends with "{logger} - {msg}"; a cache hit ("cached {host} POST ...")
# is not a request and does not match.
REQUEST_RE = re.compile(r" - ([A-Za-z0-9.-]+) (?:GET url|POST equivalent to): ")
CACHE_HIT_RE = re.compile(r" - cached ([A-Za-z0-9.-]+) POST equivalent to: ")
# A count in a label, "Fetching all-time images (1234 files)", is not part of the phase.
LABEL_COUNT_RE = re.compile(r"\((\d+)((?: [^)]*)?)\)")


@dataclasses.dataclass
class Run:
    path: str
    failed: "str | None" = None
    wall_s: "float | None" = None
    max_rss_mb: "int | None" = None
    heap_peak_mb: "int | None" = None
    max_after_gc_mb: "int | None" = None
    gc_collections: "int | None" = None
    gc_s: "float | None" = None
    process_rss_mb: "int | None" = None
    phases: dict = dataclasses.field(default_factory=dict)
    requests: dict = dataclasses.field(default_factory=dict)
    cache_hits: dict = dataclasses.field(default_factory=dict)


def _number(text):
    return float(text.replace(",", "."))


def _seconds(clock):
    """'2:07.20' or '1:02:03' as seconds."""
    total = 0.0
    for part in clock.split(":"):
        total = total * 60 + _number(part)
    return total


def _lines(path):
    opener = gzip.open if path.endswith(".gz") else open
    with opener(path, "rt", encoding="utf-8", errors="replace") as f:
        yield from f


def _log_files(run_path):
    found = []
    for folder, _, files in os.walk(os.path.join(run_path, "logs")):
        found.extend(os.path.join(folder, name) for name in files)
    return sorted(found)


def _is_app_log(path):
    name = os.path.basename(path)
    return name.startswith("scalawiki.") and (name.endswith(".log") or name.endswith(".log.gz"))


def _phase_label(label):
    return LABEL_COUNT_RE.sub(lambda m: "(N" + m.group(2) + ")", label)


def read_run(path):
    """The metrics of one run folder; `failed` says why, when the run failed."""
    run = Run(path=path)

    exit_status = None
    try:
        with open(os.path.join(path, "exit.txt"), encoding="utf-8") as f:
            exit_status = int(f.read().strip())
    except (OSError, ValueError):
        pass

    try:
        for line in _lines(os.path.join(path, "time.txt")):
            if m := WALL_RE.search(line):
                run.wall_s = _seconds(m.group(1))
            elif m := RSS_RE.search(line):
                run.max_rss_mb = round(int(m.group(1)) / 1024)
    except OSError:
        pass

    out_of_memory = False
    memory = None
    for log in _log_files(path):
        app_log = _is_app_log(log)
        for line in _lines(log):
            if OOM_MARKER in line:
                out_of_memory = True
            if m := MEMORY_RE.search(line):
                memory = m
            if not app_log:
                continue
            if m := DONE_RE.search(line):
                label = _phase_label(m.group(1))
                run.phases[label] = run.phases.get(label, 0.0) + _number(m.group(2))
            elif m := REQUEST_RE.search(line):
                host = m.group(1)
                run.requests[host] = run.requests.get(host, 0) + 1
            elif m := CACHE_HIT_RE.search(line):
                host = m.group(1)
                run.cache_hits[host] = run.cache_hits.get(host, 0) + 1

    if memory:
        run.heap_peak_mb = int(memory.group(1))
        run.max_after_gc_mb = int(memory.group(2))
        run.gc_collections = int(memory.group(5))
        run.gc_s = _number(memory.group(6))
        if memory.group(7):
            run.process_rss_mb = int(memory.group(7))

    status = "no exit status" if exit_status is None else f"exit {exit_status}"
    if out_of_memory:
        run.failed = f"out of memory ({status})"
    elif exit_status is None:
        run.failed = "run failed (no exit status in exit.txt)"
    elif exit_status != 0:
        run.failed = f"run failed ({status})"
    elif memory is None:
        run.failed = "run failed (no Memory: line in its logs)"
    elif run.wall_s is None or run.max_rss_mb is None:
        run.failed = "run failed (no wall time or maximum RSS in time.txt)"
    return run


def _median(values, low=False):
    present = [v for v in values if v is not None]
    if not present:
        return None
    return statistics.median_low(present) if low else statistics.median(present)


def median_run(runs):
    """The median of each metric over the runs; failed when any of them failed."""
    failures = [f"{os.path.basename(r.path)}: {r.failed}" for r in runs if r.failed]
    phases = {}
    for label in dict.fromkeys(label for r in runs for label in r.phases):
        phases[label] = _median([r.phases.get(label) for r in runs])
    requests = {}
    for host in dict.fromkeys(host for r in runs for host in r.requests):
        requests[host] = _median([r.requests.get(host, 0) for r in runs], low=True)
    cache_hits = {}
    for host in dict.fromkeys(host for r in runs for host in r.cache_hits):
        cache_hits[host] = _median([r.cache_hits.get(host, 0) for r in runs], low=True)
    return Run(
        path=", ".join(os.path.basename(r.path) for r in runs),
        failed="; ".join(failures) or None,
        wall_s=_median([r.wall_s for r in runs]),
        max_rss_mb=_median([r.max_rss_mb for r in runs], low=True),
        heap_peak_mb=_median([r.heap_peak_mb for r in runs], low=True),
        max_after_gc_mb=_median([r.max_after_gc_mb for r in runs], low=True),
        gc_collections=_median([r.gc_collections for r in runs], low=True),
        gc_s=_median([r.gc_s for r in runs]),
        process_rss_mb=_median([r.process_rss_mb for r in runs], low=True),
        phases=phases,
        requests=requests,
        cache_hits=cache_hits,
    )


OK = "ok"
OVER = "**over budget**"
NOT_BUDGETED = "not budgeted"


def _percent(old, new):
    if old is None or new is None:
        return "—"
    if old == 0:
        return "—" if new == 0 else "new"
    return f"{(new - old) / old * 100:+.1f} %"


def _secs(value):
    return "—" if value is None else f"{value:.1f} s"


def _mb(value):
    return "—" if value is None else f"{value} MB"


def _over(old, new, budget_percent, floor):
    if old is None or new is None:
        return False
    return new > old * (1 + budget_percent / 100) and new - old > floor


def compare(old, new, memory_budget, time_budget, allow_extra, cache_removed=False):
    """Rows (metric, old, new, change, verdict) and the status: 0 within budget, 2 over."""
    rows = []

    def budgeted(metric, o, n, show, budget, floor):
        verdict = OVER if _over(o, n, budget, floor) else OK
        rows.append((metric, show(o), show(n), _percent(o, n), verdict))

    def info(metric, o, n, show):
        rows.append((metric, show(o), show(n), _percent(o, n), NOT_BUDGETED))

    budgeted("wall time", old.wall_s, new.wall_s, _secs, time_budget, TIME_FLOOR_S)
    budgeted("max RSS", old.max_rss_mb, new.max_rss_mb, _mb, memory_budget, MEMORY_FLOOR_MB)
    budgeted(
        "max after GC", old.max_after_gc_mb, new.max_after_gc_mb, _mb, memory_budget,
        MEMORY_FLOOR_MB,
    )
    info("heap peak", old.heap_peak_mb, new.heap_peak_mb, _mb)
    info("process peak RSS (wlx)", old.process_rss_mb, new.process_rss_mb, _mb)
    info("GC collections", old.gc_collections, new.gc_collections,
         lambda v: "—" if v is None else str(v))
    info("GC time", old.gc_s, new.gc_s, _secs)

    for label in list(old.phases) + [p for p in new.phases if p not in old.phases]:
        metric = f"phase: {label}"
        o, n = old.phases.get(label), new.phases.get(label)
        if o is None or n is None:
            side = "old only" if n is None else "new only"
            rows.append((metric, _secs(o), _secs(n), "—", side))
        else:
            budgeted(metric, o, n, _secs, time_budget, TIME_FLOOR_S)

    for host in list(old.requests) + [h for h in new.requests if h not in old.requests]:
        o, n = old.requests.get(host, 0), new.requests.get(host, 0)
        extra = allow_extra.get(host, 0)
        hits = old.cache_hits.get(host, 0) if cache_removed else 0
        allowed = extra + hits
        if n > o + allowed:
            verdict = OVER
        elif n > o:
            if not hits:
                detail = ""
            elif not extra:
                detail = ": old cache hits"
            else:
                detail = f": {extra} extra, {hits} old cache hits"
            verdict = f"ok (allowed +{allowed}{detail})"
        else:
            verdict = OK
        rows.append((f"requests to {host}", str(o), str(n), f"{n - o:+d}", verdict))

    for host in list(old.cache_hits) + [h for h in new.cache_hits if h not in old.cache_hits]:
        o, n = old.cache_hits.get(host, 0), new.cache_hits.get(host, 0)
        rows.append((f"cache hits at {host}", str(o), str(n), f"{n - o:+d}", NOT_BUDGETED))

    status = 2 if any(row[4] == OVER for row in rows) else 0
    return rows, status


def _allow_extra(values):
    allowed = {}
    for value in values or []:
        host, sep, count = value.partition("=")
        if not sep or not host or not count.isdigit():
            raise SystemExit(f"summarize: --allow-extra takes {{host}}={{n}}, not {value!r}")
        allowed[host] = allowed.get(host, 0) + int(count)
    return allowed


def _section(scenario, old_runs, new_runs, memory_budget, time_budget, allow_extra,
             cache_removed=False, warm_runs=()):
    lines = [f"## {scenario}", ""]
    failed = [r for r in list(warm_runs) + old_runs + new_runs if r.failed]
    if failed:
        lines += [
            "**Failed:** a run failed, so no numbers are compared for this scenario.",
            "",
            "| run | outcome |",
            "|---|---|",
        ]
        for side, runs in (("warm-up", list(warm_runs)), ("old", old_runs), ("new", new_runs)):
            for run in runs:
                outcome = run.failed or "ok"
                lines.append(f"| {side} `{os.path.basename(run.path)}` | {outcome} |")
        return lines, 1

    old, new = median_run(old_runs), median_run(new_runs)
    rows, status = compare(old, new, memory_budget, time_budget, allow_extra, cache_removed)
    median = "the median of each metric" if max(len(old_runs), len(new_runs)) > 1 else "one run each"
    lines += [
        f"Old: {len(old_runs)} run(s), new: {len(new_runs)} run(s); {median}. "
        f"Budgets: memory +{memory_budget:g} %, time +{time_budget:g} %"
        + (", extra requests " + ", ".join(f"{h} +{n}" for h, n in allow_extra.items())
           if allow_extra else "")
        + ("; cache removed: the old build's cache hits are allowed as requests"
           if cache_removed else "")
        + ".",
        "",
        "| metric | old | new | change | verdict |",
        "|---|---|---|---|---|",
    ]
    lines += [f"| {' | '.join(row)} |" for row in rows]
    over = [row[0] for row in rows if row[4] == OVER]
    lines += ["", f"**Over budget:** {', '.join(over)}." if over else "**Within budget.**"]
    return lines, status


def main(argv):
    parser = argparse.ArgumentParser(
        prog="summarize.py", description="Compare the run folders of two wlx builds."
    )
    parser.add_argument("--scenario", required=True)
    parser.add_argument("--old", nargs="+", required=True, metavar="DIR")
    parser.add_argument("--new", nargs="+", required=True, metavar="DIR")
    parser.add_argument("--warm", nargs="+", default=[], metavar="DIR",
                        help="the unmeasured warm-up runs; a failed one fails the scenario")
    parser.add_argument("--allow-extra", action="append", metavar="HOST=N")
    parser.add_argument("--cache-removed", action="store_true",
                        help="the new build has no request cache (phase 2 on)")
    parser.add_argument("--memory-budget", type=float, default=5.0, metavar="PERCENT")
    parser.add_argument("--time-budget", type=float, default=10.0, metavar="PERCENT")
    args = parser.parse_args(argv)

    allow_extra = _allow_extra(args.allow_extra)
    old_runs = [read_run(p) for p in args.old]
    new_runs = [read_run(p) for p in args.new]
    lines, status = _section(
        args.scenario, old_runs, new_runs, args.memory_budget, args.time_budget, allow_extra,
        args.cache_removed, [read_run(p) for p in args.warm],
    )
    print("\n".join(lines))
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
