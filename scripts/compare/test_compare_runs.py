"""End-to-end tests of compare-runs.sh with a fake run-stats.sh (no java, no wiki).

The fake stands in for run-stats.sh through COMPARE_RUN_STATS_OVERRIDE, the script's
test-only hook. Each fake "jar" is a small text file the fake reads: `exit={status}` and
`page={text}` (the text of its one dry-run page).
"""

import os
import shutil
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "compare-runs.sh")

FAKE_RUN_STATS = r"""#!/usr/bin/env bash
set -euo pipefail
jar_exit=$(sed -n 's/^exit=//p' "$SW_JAR")
warm_exit=$(sed -n 's/^warm_exit=//p' "$SW_JAR")
oom=""
if [[ -n "$warm_exit" && "$PWD" == */warm/* ]]; then jar_exit="$warm_exit"; oom=yes; fi
page=$(sed -n 's/^page=//p' "$SW_JAR")
printf '%s\n' "$@" > args.txt
printf '%s\n' "$JAVA_OPTS" > java-opts.txt
if [[ -n "${SCALAWIKI_LOGIN:-}${SCALAWIKI_PASSWORD:-}" ]]; then touch credentials-seen; fi
mkdir -p logs dry-run/uk.wikipedia.org
{
  echo "2026-12-18 03:00:01.000 INFO  [pool-1-thread-1] org.scalawiki.MwBotImpl - commons.wikimedia.org GET url: https://commons.wikimedia.org/w/api.php?action=query&n=1"
  echo "2026-12-18 03:00:02.000 INFO  [pool-1-thread-2] org.scalawiki.MwBotImpl - uk.wikipedia.org POST equivalent to: https://uk.wikipedia.org/w/api.php?action=query&n=2"
  echo "2026-12-18 03:00:03.000 INFO  [main] o.s.w.stat.progress.Progress - DONE  Fetching monument lists (0.1s)"
} >> logs/scalawiki.log
printf '%s\n' "$page" > "dry-run/uk.wikipedia.org/Example page.wiki"
# CachedBot's request cache: each run adds one entry to what it found
mkdir -p http-cache
echo "entry" >> http-cache/entries.txt
if [[ "$jar_exit" == 0 ]]; then
  memory="Memory: heap peak 120 MB, max after GC 80 MB, limit 1024 MB (committed 200 MB); GC: 5 collections, 0.1 s, process peak RSS 300 MB"
  echo "$memory" >&2
  echo "2026-12-18 03:00:04.000 INFO  [main] o.s.wlx.stat.MemoryStats$ - $memory" >> logs/scalawiki.log
elif [[ -n "$oom" ]]; then
  echo "Terminating due to java.lang.OutOfMemoryError: Java heap space" >&2
else
  echo "Exception in thread \"main\" java.io.IOException: example failure" >&2
fi
exit "$jar_exit"
"""


class CompareRunsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="compare-runs-test-")
        self.addCleanup(shutil.rmtree, self.tmp)
        self.fake = self.write("fake-run-stats.sh", FAKE_RUN_STATS)
        os.chmod(self.fake, 0o755)
        self.cache = os.path.join(self.tmp, "csv-cache")
        os.makedirs(self.cache)
        self.write(os.path.join("csv-cache", "wlm-ua-2025-images.csv"), "id,title\n1,Example.jpg\n")
        self.out = os.path.join(self.tmp, "out")

    def write(self, rel, text):
        path = os.path.join(self.tmp, rel)
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)
        return path

    def compare(self, old_jar, new_jar, *extra):
        env = dict(os.environ)
        env["COMPARE_RUN_STATS_OVERRIDE"] = self.fake
        # must never reach a run (the script unsets them); not a real credential
        env["SCALAWIKI_LOGIN"] = "unused"
        env["SCALAWIKI_PASSWORD"] = "unused"
        args = [
            SCRIPT, "--old", old_jar, "--new", new_jar, "--cache", self.cache,
            "--out", self.out, "--scenarios", "cached", *extra,
        ]
        result = subprocess.run(args, env=env, capture_output=True, text=True, timeout=300)
        report = os.path.join(self.out, "report.md")
        text = ""
        if os.path.exists(report):
            with open(report, encoding="utf-8") as f:
                text = f.read()
        return result, text

    def run_folder(self, side, n):
        return os.path.join(self.out, "cached", f"{side}-{n}")

    def test_within_budget(self):
        old = self.write("old.jar", "exit=0\npage=old text\n")
        new = self.write("new.jar", "exit=0\npage=new text\n")
        result, report = self.compare(old, new)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr + report)

        self.assertIn("## cached", report)
        self.assertIn("**Within budget.**", report)
        self.assertIn("| requests to uk.wikipedia.org | 1 | 1 |", report)
        # the dry-run page differs between the builds, the caches do not
        self.assertIn("dry-run/: 1 file(s) differ", report)
        self.assertIn("uk.wikipedia.org/Example page.wiki", report)
        self.assertIn("csv-cache/: no differences", report)

        for side in ("old", "new"):
            for n in (1, 2, 3):
                run = self.run_folder(side, n)
                for name in ("time.txt", "exit.txt", "wlx-daily.sh", "wlx-resync.sh",
                             "run-stats.sh", os.path.join("csv-cache", "wlm-ua-2025-images.csv")):
                    self.assertTrue(os.path.exists(os.path.join(run, name)), (run, name))
                self.assertFalse(os.path.exists(os.path.join(run, "credentials-seen")), run)
                with open(os.path.join(run, "args.txt"), encoding="utf-8") as f:
                    args = f.read().split("\n")
                self.assertIn("--dry-run", args)
                self.assertIn("wlm-ua", args)
                with open(os.path.join(run, "java-opts.txt"), encoding="utf-8") as f:
                    opts = f.read()
                self.assertIn("-Xmx1g", opts)
                self.assertIn("-XX:+ExitOnOutOfMemoryError", opts)

    def test_cached_runs_start_from_a_warmed_request_cache(self):
        old = self.write("old.jar", "exit=0\npage=old text\n")
        new = self.write("new.jar", "exit=0\npage=new text\n")
        result, report = self.compare(old, new)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr + report)
        for side in ("old", "new"):
            warm = os.path.join(self.out, "warm", f"{side}-1")
            with open(os.path.join(warm, "http-cache", "entries.txt"), encoding="utf-8") as f:
                self.assertEqual(f.read().count("entry"), 1, warm)
            for n in (1, 2, 3):
                run = self.run_folder(side, n)
                # a copy of the warm-up's cache, then the run's own entry
                with open(os.path.join(run, "http-cache", "entries.txt"), encoding="utf-8") as f:
                    self.assertEqual(f.read().count("entry"), 2, run)
        # the warm-up is not measured
        self.assertIn("Old: 3 run(s), new: 3 run(s)", report)
        self.assertIn("warm-up", report)

    def test_cached_runs_start_from_a_given_request_cache(self):
        old = self.write("old.jar", "exit=0\npage=old text\n")
        new = self.write("new.jar", "exit=0\npage=new text\n")
        given = os.path.join(self.tmp, "http-cache")
        os.makedirs(given)
        self.write(os.path.join("http-cache", "entries.txt"), "entry\nentry\nentry\n")
        result, report = self.compare(old, new, "--http-cache", given)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr + report)
        self.assertFalse(os.path.exists(os.path.join(self.out, "warm")))
        for side in ("old", "new"):
            for n in (1, 2, 3):
                run = self.run_folder(side, n)
                with open(os.path.join(run, "http-cache", "entries.txt"), encoding="utf-8") as f:
                    self.assertEqual(f.read().count("entry"), 4, run)
        # the given copy is never written to
        with open(os.path.join(given, "entries.txt"), encoding="utf-8") as f:
            self.assertEqual(f.read().count("entry"), 3)
        self.assertIn("a copy of the given http-cache/", report)

    def test_failed_new_run(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=1\npage=same text\n")
        result, report = self.compare(old, new)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr + report)
        self.assertIn("run failed (exit 1)", report)
        self.assertNotIn("| wall time |", report)

    def test_failed_new_warm_up_run(self):
        # the new jar runs out of memory only on its cold-cache warm-up run
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\nwarm_exit=3\npage=same text\n")
        result, report = self.compare(old, new)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr + report)
        self.assertIn("warm-up", report)
        self.assertIn("out of memory", report)
        self.assertNotIn("| wall time |", report)
        self.assertNotIn("Within budget", report)

    def test_failed_old_warm_up_run(self):
        old = self.write("old.jar", "exit=0\nwarm_exit=1\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        result, report = self.compare(old, new)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr + report)
        self.assertNotIn("| wall time |", report)


if __name__ == "__main__":
    unittest.main()
