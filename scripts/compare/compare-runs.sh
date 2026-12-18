#!/usr/bin/env bash
#
# Compare two wlx builds: run each on its own copy of a csv-cache/, as the server runs it
# (dry run, anonymous, the server's JVM options), then report the dry-run and cache
# differences, the time, the memory and the API requests per wiki.
#
#   scripts/compare/compare-runs.sh --old {jar} --new {jar} --cache {csv-cache dir} --out {dir}
#       [--scenarios cached,resync,fresh,wle] [--wle-year {year}] [--allow-extra {host}={n}]...
#
# Scenarios (default: all four, in this order):
#   cached  wlx-daily.sh --dry-run on a copy of --cache, three runs per jar, old and new
#           alternating, the median of each metric compared;
#   resync  wlx-resync.sh --dry-run on a copy of --cache, once per jar;
#   fresh   wlx-daily.sh --dry-run on an empty csv-cache/, once per jar, old then new:
#           every year is fetched from Commons, which takes hours;
#   wle     run-stats.sh --campaign wle-ua --year {wle-year} --regional-stat --authors-stat
#           --special-nominations --dry-run --no-progress, once per jar
#           (--wle-year defaults to last year).
#
# Each run gets a fresh folder {out}/{scenario}/{old|new}-{n}/ with copies of
# scripts/server/wlx-daily.sh, scripts/server/wlx-resync.sh and run-stats.sh, its own
# csv-cache/, and after the run its dry-run/, logs/, time.txt (/usr/bin/time -v) and
# exit.txt (the exit status). Runs go one after another, never two at once.
# After each scenario the first old and new runs' dry-run/ and csv-cache/ are compared
# (diff -r) and summarize.py writes the scenario's table; everything goes to
# {out}/report.md. --allow-extra is passed on to summarize.py (known extra API requests).
#
# Exit status: 0 within budget, 1 if a run failed, 2 if over budget (the worst scenario's).
#
# The runs are anonymous: SCALAWIKI_LOGIN and SCALAWIKI_PASSWORD are unset, so with
# --dry-run nothing is published and no account is used.
#
# TEST ONLY: COMPARE_RUN_STATS_OVERRIDE={script} copies that script into each run folder
# in place of run-stats.sh, so test_compare_runs.py can run this without java or a wiki.
# Never set it for a real comparison; the report says when it was set.
#
set -euo pipefail

unset SCALAWIKI_LOGIN SCALAWIKI_PASSWORD

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../.." && pwd)"

usage() {
  sed -n '7,8p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2
  exit 64
}

fail() {
  echo "compare-runs: $*" >&2
  exit 64
}

old_jar="" new_jar="" cache="" out=""
scenarios="cached,resync,fresh,wle"
wle_year=$(( $(date +%Y) - 1 ))
allow_extra=()
while (( $# > 0 )); do
  case "$1" in
    --old) old_jar="${2:-}"; shift 2 || usage ;;
    --new) new_jar="${2:-}"; shift 2 || usage ;;
    --cache) cache="${2:-}"; shift 2 || usage ;;
    --out) out="${2:-}"; shift 2 || usage ;;
    --scenarios) scenarios="${2:-}"; shift 2 || usage ;;
    --wle-year) wle_year="${2:-}"; shift 2 || usage ;;
    --allow-extra) allow_extra+=(--allow-extra "${2:-}"); shift 2 || usage ;;
    -h|--help) usage ;;
    *) fail "unknown argument: $1" ;;
  esac
done

[[ -n "$old_jar" && -n "$new_jar" && -n "$cache" && -n "$out" ]] || usage
[[ -f "$old_jar" ]] || fail "--old: no such file: $old_jar"
[[ -f "$new_jar" ]] || fail "--new: no such file: $new_jar"
[[ -d "$cache" ]] || fail "--cache: no such directory: $cache"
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
  if command -v java >/dev/null; then
    echo "- java: $(java -version 2>&1 | head -1)"
  fi
  echo "- JVM options: -Xmx1g -XX:+ExitOnOutOfMemoryError, and run-stats.sh's own"
  if [[ -n "$override" ]]; then
    echo
    echo "**Test run:** run-stats.sh was replaced by COMPARE_RUN_STATS_OVERRIDE; these are not wlx numbers."
  fi
  echo
} > "$report"

# One run: a fresh folder, the scripts, the cache, the command under /usr/bin/time.
run_one() {
  local scenario="$1" side="$2" n="$3" jar="$4"
  local run="$out/$scenario/$side-$n"
  mkdir -p "$run/logs"
  cp "$repo/scripts/server/wlx-daily.sh" "$repo/scripts/server/wlx-resync.sh" "$run/"
  if [[ -n "$override" ]]; then
    cp "$override" "$run/run-stats.sh"
  else
    cp "$repo/run-stats.sh" "$run/run-stats.sh"
  fi
  chmod +x "$run/wlx-daily.sh" "$run/wlx-resync.sh" "$run/run-stats.sh"
  mkdir "$run/csv-cache"
  if [[ "$scenario" != fresh ]]; then
    cp -a "$cache/." "$run/csv-cache/"
  fi

  local java_opts='-Xmx1g' cmd
  case "$scenario" in
    cached|fresh) cmd=("$run/wlx-daily.sh" --dry-run) ;;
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
    exec env -u SCALAWIKI_LOGIN -u SCALAWIKI_PASSWORD TZ=Europe/Kyiv \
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

for scenario in "${scenario_list[@]}"; do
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

  status=0
  python3 -I "$here/summarize.py" --scenario "$scenario" \
    --old "$out/$scenario"/old-* --new "$out/$scenario"/new-* \
    ${allow_extra[@]+"${allow_extra[@]}"} >> "$report" || status=$?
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
