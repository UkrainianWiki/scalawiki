#!/usr/bin/env bash
#
# Compare two wlx builds: run each on its own copy of a csv-cache/, as the server runs it
# (dry run, anonymous, the server's JVM options), then report the dry-run and cache
# differences, the time, the memory and the API requests per wiki.
#
#   scripts/compare/compare-runs.sh --old {jar} --new {jar} --cache {csv-cache dir} --out {dir}
#       [--scenarios cached,resync,fresh,wle] [--wle-year {year}] [--allow-extra {host}={n}]...
#       [--http-cache {dir}] [--cache-removed] [--old-java {home}] [--new-java {home}]
#       [--old-run-stats {file}]
#
# Scenarios (default: all four, in this order):
#   cached  wlx-daily.sh --dry-run on a copy of --cache, three runs per jar, old and new
#           alternating, the median of each metric compared;
#   resync  wlx-resync.sh --dry-run on a copy of --cache, once per jar;
#   (cached and resync start from a request cache, as the server's runs find the one the
#   runs before left: CachedBot keeps http-cache/, and wlx-daily.sh prunes it at 14 days.
#   Each run gets its own copy of --http-cache, a copy of the server's, when given; else
#   each jar first makes one unmeasured warm-up run, {out}/warm/{old|new}-1/, the daily
#   command on a copy of --cache, and each run gets a copy of that run's http-cache/;
#   a failed warm-up run fails the cached and resync scenarios, with no numbers.
#   The fresh and wle runs start without one.)
#   fresh   wlx-daily.sh --dry-run on an empty csv-cache/, once per jar, old then new:
#           every year is fetched from Commons, which takes hours;
#   wle     run-stats.sh --campaign wle-ua --year {wle-year} --regional-stat --authors-stat
#           --special-nominations --dry-run --no-progress, once per jar
#           (--wle-year defaults to last year).
#
# Each run gets a fresh folder {out}/{scenario}/{old|new}-{n}/ with copies of
# scripts/server/wlx-daily.sh, scripts/server/wlx-resync.sh and run-stats.sh, its own
# csv-cache/ (and http-cache/, see above), and after the run its dry-run/, logs/, time.txt (/usr/bin/time -v) and
# exit.txt (the exit status). Runs go one after another, never two at once.
# After each scenario the first old and new runs' dry-run/ and csv-cache/ are compared
# (diff -r) and summarize.py writes the scenario's table; everything goes to
# {out}/report.md. --allow-extra is passed on to summarize.py (known extra API requests),
# and so is --cache-removed (the new jar has no request cache: the old jar's cache hits
# are allowed as requests).
#
# --old-java and --new-java run one side on a JDK of its own: every run of that side, the
# warm-up included, gets JAVA_HOME={home}. A side without the option runs with JAVA_HOME
# unset, so run-stats.sh takes java from PATH. A {home} without an executable bin/java
# stops the script before any run, with exit status 2.
#
# --old-run-stats gives the old side's runs, the warm-up included, {file} as their
# run-stats.sh instead of the repository's: an old jar on a JDK the current run-stats.sh
# refuses needs the launcher of its own release. A {file} that is not a regular file
# stops the script before any run, with exit status 2.
#
# Exit status: 0 within budget, 1 if a run failed, 2 if over budget (the worst scenario's);
# 2 also for a bad --old-java, --new-java or --old-run-stats, before any run.
#
# The runs are anonymous: SCALAWIKI_LOGIN, SCALAWIKI_PASSWORD, MEDIAWIKI4S_BOT_USER and
# MEDIAWIKI4S_BOT_PASSWORD are unset, so with --dry-run nothing is published and no account
# is used.
#
# TEST ONLY: COMPARE_RUN_STATS_OVERRIDE={script} copies that script into each run folder
# in place of run-stats.sh (and of --old-run-stats' file), so test_compare_runs.py can run
# this without java or a wiki. Never set it for a real comparison; the report says when it
# was set.
#
set -euo pipefail

unset SCALAWIKI_LOGIN SCALAWIKI_PASSWORD MEDIAWIKI4S_BOT_USER MEDIAWIKI4S_BOT_PASSWORD

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../.." && pwd)"

usage() {
  sed -n '7,10p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2
  exit 64
}

fail() {
  echo "compare-runs: $*" >&2
  exit 64
}

old_jar="" new_jar="" cache="" out="" http_cache=""
old_java="" new_java="" old_run_stats=""
scenarios="cached,resync,fresh,wle"
wle_year=$(( $(date +%Y) - 1 ))
allow_extra=()
cache_removed=()
# A JDK or launcher option given an empty value (an unset variable, say) would fall back
# to the default silently: refuse it with status 2, as an invalid value.
not_empty() {
  if (( $# >= 2 )) && [[ -z "$2" ]]; then
    echo "compare-runs: $1: empty value" >&2
    exit 2
  fi
}
while (( $# > 0 )); do
  case "$1" in
    --old) old_jar="${2:-}"; shift 2 || usage ;;
    --new) new_jar="${2:-}"; shift 2 || usage ;;
    --cache) cache="${2:-}"; shift 2 || usage ;;
    --http-cache) http_cache="${2:-}"; shift 2 || usage ;;
    --old-java) not_empty "$@"; old_java="${2:-}"; shift 2 || usage ;;
    --new-java) not_empty "$@"; new_java="${2:-}"; shift 2 || usage ;;
    --old-run-stats) not_empty "$@"; old_run_stats="${2:-}"; shift 2 || usage ;;
    --out) out="${2:-}"; shift 2 || usage ;;
    --scenarios) scenarios="${2:-}"; shift 2 || usage ;;
    --wle-year) wle_year="${2:-}"; shift 2 || usage ;;
    --allow-extra) allow_extra+=(--allow-extra "${2:-}"); shift 2 || usage ;;
    --cache-removed) cache_removed=(--cache-removed); shift ;;
    -h|--help) usage ;;
    *) fail "unknown argument: $1" ;;
  esac
done

[[ -n "$old_jar" && -n "$new_jar" && -n "$cache" && -n "$out" ]] || usage
[[ -f "$old_jar" ]] || fail "--old: no such file: $old_jar"
[[ -f "$new_jar" ]] || fail "--new: no such file: $new_jar"
[[ -d "$cache" ]] || fail "--cache: no such directory: $cache"
[[ -z "$http_cache" || -d "$http_cache" ]] || fail "--http-cache: no such directory: $http_cache"
# The absolute, physical path of a --old-java or --new-java value (links resolved, so
# a `..` after a link names the JDK checked here). run-stats.sh falls back to java
# from PATH without a bin/java there, which would compare the wrong JDK.
jdk_home() {
  local option="$1" home="$2"
  if [[ ! -d "$home" || ! -x "$home/bin/java" ]]; then
    echo "compare-runs: $option: no JDK (bin/java) in: $home" >&2
    exit 2
  fi
  realpath "$home"
}
[[ -z "$old_java" ]] || old_java="$(jdk_home --old-java "$old_java")"
[[ -z "$new_java" ]] || new_java="$(jdk_home --new-java "$new_java")"
if [[ -n "$old_run_stats" ]]; then
  if [[ ! -f "$old_run_stats" ]]; then
    echo "compare-runs: --old-run-stats: no such file: $old_run_stats" >&2
    exit 2
  fi
  old_run_stats="$(realpath "$old_run_stats")"
fi
[[ "$wle_year" =~ ^[0-9]{4}$ ]] || fail "--wle-year: not a year: $wle_year"
if [[ -e "$out" ]] && [[ -n "$(ls -A "$out")" ]]; then
  fail "--out: $out exists and is not empty"
fi

IFS=',' read -r -a scenario_list <<< "$scenarios"
(( ${#scenario_list[@]} > 0 )) || fail "--scenarios: none given"
for scenario in "${scenario_list[@]}"; do
  case "$scenario" in
    cached|resync|fresh|wle) ;;
    *) fail "--scenarios: unknown scenario '$scenario' (cached, resync, fresh, wle)" ;;
  esac
done

[[ -x /usr/bin/time ]] && /usr/bin/time -v true >/dev/null 2>&1 \
  || fail "needs GNU time as /usr/bin/time (with -v)"

override="${COMPARE_RUN_STATS_OVERRIDE:-}"
if [[ -n "$override" ]]; then
  [[ -f "$override" ]] || fail "COMPARE_RUN_STATS_OVERRIDE: no such file: $override"
fi

mkdir -p "$out"
old_jar="$(realpath "$old_jar")"
new_jar="$(realpath "$new_jar")"
cache="$(realpath "$cache")"
[[ -z "$http_cache" ]] || http_cache="$(realpath "$http_cache")"
out="$(realpath "$out")"
report="$out/report.md"

jar_line() {
  printf '`%s` (sha256 %s)' "$(basename "$1")" "$(sha256sum "$1" | cut -c1-12)"
}

{
  echo "# Two wlx builds compared"
  echo
  echo "- old: $(jar_line "$old_jar")"
  echo "- new: $(jar_line "$new_jar")"
  echo "- scenarios: ${scenario_list[*]}$( [[ " ${scenario_list[*]} " == *" wle "* ]] && echo " (wle year $wle_year)")"
  echo "- started: $(date -u '+%Y-%m-%d %H:%M UTC'), on $(uname -srm), $(nproc) CPUs"
  for side in old new; do
    home_var="${side}_java"
    if [[ -n "${!home_var}" ]]; then
      echo "- $side java: $("${!home_var}/bin/java" -version 2>&1 | head -1)"
    elif command -v java >/dev/null; then
      echo "- $side java: $(java -version 2>&1 | head -1) (from PATH)"
    fi
  done
  if [[ -n "$old_run_stats" ]]; then
    echo "- old run-stats.sh: $(jar_line "$old_run_stats")"
  fi
  echo "- JVM options: -Xmx1g -XX:+ExitOnOutOfMemoryError, and run-stats.sh's own"
  if [[ -n "$override" ]]; then
    echo
    echo "**Test run:** run-stats.sh was replaced by COMPARE_RUN_STATS_OVERRIDE; these are not wlx numbers."
  fi
  echo
} > "$report"

# One run: a fresh folder, the scripts, the caches, the command under /usr/bin/time.
run_one() {
  local scenario="$1" side="$2" n="$3" jar="$4"
  local run="$out/$scenario/$side-$n"
  local seed="${http_cache:-$out/warm/$side-1/http-cache}"
  local home_var="${side}_java"
  local java_env=(-u JAVA_HOME)
  [[ -z "${!home_var}" ]] || java_env=(JAVA_HOME="${!home_var}")
  mkdir -p "$run/logs"
  cp "$repo/scripts/server/wlx-daily.sh" "$repo/scripts/server/wlx-resync.sh" "$run/"
  if [[ -n "$override" ]]; then
    cp "$override" "$run/run-stats.sh"
  else
    local launcher="$repo/run-stats.sh"
    [[ "$side" != old || -z "$old_run_stats" ]] || launcher="$old_run_stats"
    cp "$launcher" "$run/run-stats.sh"
  fi
  chmod +x "$run/wlx-daily.sh" "$run/wlx-resync.sh" "$run/run-stats.sh"
  mkdir "$run/csv-cache"
  if [[ "$scenario" != fresh ]]; then
    cp -a "$cache/." "$run/csv-cache/"
  fi
  if [[ "$scenario" == cached || "$scenario" == resync ]]; then
    mkdir "$run/http-cache"
    if [[ -d "$seed" ]]; then
      cp -a "$seed/." "$run/http-cache/"
    fi
  fi

  local java_opts='-Xmx1g' cmd
  case "$scenario" in
    warm|cached|fresh) cmd=("$run/wlx-daily.sh" --dry-run) ;;
    resync) cmd=("$run/wlx-resync.sh" --dry-run) ;;
    wle)
      # run-stats.sh directly: the server scripts would add this option themselves
      java_opts='-Xmx1g -XX:+ExitOnOutOfMemoryError'
      cmd=("$run/run-stats.sh" --campaign wle-ua --year "$wle_year" --regional-stat
           --authors-stat --special-nominations --dry-run --no-progress)
      ;;
  esac

  echo "compare-runs: $scenario $side-$n started $(date '+%H:%M:%S')"
  local status=0
  (
    cd "$run"
    # env takes its -u options before the first assignment
    exec env -u SCALAWIKI_LOGIN -u SCALAWIKI_PASSWORD \
      -u MEDIAWIKI4S_BOT_USER -u MEDIAWIKI4S_BOT_PASSWORD "${java_env[@]}" TZ=Europe/Kyiv \
      SW_JAR="$jar" JAVA_OPTS="$java_opts" \
      /usr/bin/time -v -o "$run/time.txt" "${cmd[@]}"
  ) > "$run/logs/run-output.txt" 2>&1 || status=$?
  echo "$status" > "$run/exit.txt"
  echo "compare-runs: $scenario $side-$n exit $status, $(sed -n 's/.*Elapsed (wall clock) time (h:mm:ss or m:ss): //p' "$run/time.txt" 2>/dev/null)"
}

# diff -r of one folder of the first old and new runs, as a report paragraph.
differences() {
  local scenario="$1" dir="$2"
  local base="$out/$scenario"
  if [[ ! -d "$base/old-1/$dir" && ! -d "$base/new-1/$dir" ]]; then
    echo "- $dir/: absent on both sides"
    return
  fi
  local listing
  listing="$(cd "$base" && diff -rq "old-1/$dir" "new-1/$dir" 2>&1)" || true
  if [[ -z "$listing" ]]; then
    echo "- $dir/: no differences"
  else
    echo "- $dir/: $(printf '%s\n' "$listing" | wc -l) file(s) differ"
    echo
    echo '```text'
    printf '%s\n' "$listing"
    echo '```'
    echo
  fi
}

# The worse of two statuses: 1 (a run failed) is worse than 2 (over budget), than 0.
rank() {
  case "$1" in
    0) echo 0 ;;
    2) echo 1 ;;
    *) echo 2 ;;
  esac
}
worst=0
note_status() {
  if (( $(rank "$1") > $(rank "$worst") )); then
    worst="$1"
    (( worst == 0 || worst == 1 || worst == 2 )) || worst=1
  fi
}

# The warm-up runs of the request cache, once per jar, before the first scenario that
# uses them; not measured.
warmed=0
warm_up() {
  (( warmed == 0 )) || return 0
  warmed=1
  if [[ -n "$http_cache" ]]; then
    echo "Request cache: each cached and resync run starts from a copy of the given http-cache/." >> "$report"
    echo >> "$report"
    return 0
  fi
  run_one warm old 1 "$old_jar"
  run_one warm new 1 "$new_jar"
  {
    echo "Request cache: one unmeasured warm-up run per jar (warm/old-1, warm/new-1, exit"
    echo "$(cat "$out/warm/old-1/exit.txt") and $(cat "$out/warm/new-1/exit.txt")); each cached and resync run starts"
    echo "from a copy of its jar's warm-up http-cache/."
    echo
  } >> "$report"
}

for scenario in "${scenario_list[@]}"; do
  if [[ "$scenario" == cached || "$scenario" == resync ]]; then
    warm_up
  fi
  case "$scenario" in
    cached)
      for n in 1 2 3; do
        run_one cached old "$n" "$old_jar"
        run_one cached new "$n" "$new_jar"
      done
      ;;
    *)
      run_one "$scenario" old 1 "$old_jar"
      run_one "$scenario" new 1 "$new_jar"
      ;;
  esac

  # the measured cached and resync runs start from the warm-up runs' request cache
  warm=()
  if [[ ( "$scenario" == cached || "$scenario" == resync ) && -d "$out/warm" ]]; then
    warm=(--warm "$out/warm"/old-1 "$out/warm"/new-1)
  fi
  status=0
  python3 -I "$here/summarize.py" --scenario "$scenario" \
    --old "$out/$scenario"/old-* --new "$out/$scenario"/new-* ${warm[@]+"${warm[@]}"} \
    ${allow_extra[@]+"${allow_extra[@]}"} ${cache_removed[@]+"${cache_removed[@]}"} \
    >> "$report" || status=$?
  note_status "$status"
  {
    echo
    echo "### Differences between old-1 and new-1"
    echo
    differences "$scenario" dry-run
    differences "$scenario" csv-cache
    echo
  } >> "$report"
done

echo "compare-runs: report in $report (exit $worst)"
exit "$worst"
