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
from unittest import mock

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
printf '%s\n' "${JAVA_HOME:-none}" > java-home.txt
seen="${SCALAWIKI_LOGIN:-}${SCALAWIKI_PASSWORD:-}"
seen+="${MEDIAWIKI4S_BOT_USER:-}${MEDIAWIKI4S_BOT_PASSWORD:-}"
if [[ -n "$seen" ]]; then touch credentials-seen; fi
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

    def compare(self, old_jar, new_jar, *extra, override=True):
        env = dict(os.environ)
        env.pop("COMPARE_RUN_STATS_OVERRIDE", None)
        if override:
            env["COMPARE_RUN_STATS_OVERRIDE"] = self.fake
        # must never reach a run (the script unsets them); not a real credential
        for name in ("SCALAWIKI_LOGIN", "SCALAWIKI_PASSWORD",
                     "MEDIAWIKI4S_BOT_USER", "MEDIAWIKI4S_BOT_PASSWORD"):
            env[name] = "unused"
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

    def fake_jdk(self, name):
        home = os.path.join(self.tmp, name)
        os.makedirs(os.path.join(home, "bin"))
        java = self.write(os.path.join(name, "bin", "java"),
                          f"#!/bin/sh\necho 'openjdk version \"{name}\"' >&2\n"
                          '[ "$1" = -version ]\n')
        os.chmod(java, 0o755)
        return home

    def java_homes(self, side):
        folders = [os.path.join(self.out, "warm", f"{side}-1")]
        folders += [self.run_folder(side, n) for n in (1, 2, 3)]
        homes = []
        for folder in folders:
            with open(os.path.join(folder, "java-home.txt"), encoding="utf-8") as f:
                homes.append(f.read().strip())
        return homes

    def test_per_side_java_home(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        old_home = self.fake_jdk("jdk-old")
        new_home = self.fake_jdk("jdk-new")
        result, report = self.compare(old, new, "--old-java", old_home, "--new-java", new_home)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr + report)
        # the warm-up run and the three measured ones of each side
        self.assertEqual(self.java_homes("old"), [old_home] * 4)
        self.assertEqual(self.java_homes("new"), [new_home] * 4)
        self.assertIn('- old java: openjdk version "jdk-old"', report)
        self.assertIn('- new java: openjdk version "jdk-new"', report)

    def test_without_java_options_java_home_is_unset(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        with mock.patch.dict(os.environ, {"JAVA_HOME": self.fake_jdk("jdk-env")}):
            result, report = self.compare(old, new)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr + report)
        self.assertEqual(self.java_homes("old"), ["none"] * 4)
        self.assertEqual(self.java_homes("new"), ["none"] * 4)

    def test_java_home_that_is_no_jdk_stops_before_any_run(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        empty = os.path.join(self.tmp, "no-jdk")
        os.makedirs(empty)
        # not a directory, and a directory without bin/java (run-stats.sh would
        # fall back to java from PATH)
        for option in ("--old-java", "--new-java"):
            for home in (os.path.join(self.tmp, "absent"), old, empty):
                result, _ = self.compare(old, new, option, home)
                self.assertEqual(result.returncode, 2, (option, home, result.stderr))
                self.assertIn(option, result.stderr)
                self.assertFalse(os.path.exists(self.out), (option, home))

    def test_java_home_through_a_link_and_dot_dot_is_the_validated_one(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        # logical/link points to physical/child, so logical/link/../jdk is physical/jdk;
        # dropping the .. without resolving the link would give logical/jdk instead
        physical_jdk = self.fake_jdk(os.path.join("physical", "jdk"))
        os.makedirs(os.path.join(self.tmp, "physical", "child"))
        self.fake_jdk(os.path.join("logical", "jdk"))
        os.symlink(os.path.join(self.tmp, "physical", "child"),
                   os.path.join(self.tmp, "logical", "link"))
        home = os.path.join(self.tmp, "logical", "link", "..", "jdk")
        result, report = self.compare(old, new, "--old-java", home)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr + report)
        self.assertEqual(self.java_homes("old"), [os.path.realpath(physical_jdk)] * 4)

    def test_empty_option_value_stops_before_any_run(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        for option in ("--old-java", "--new-java", "--old-run-stats"):
            result, _ = self.compare(old, new, option, "")
            self.assertEqual(result.returncode, 2, (option, result.stderr))
            self.assertIn(option, result.stderr)
            self.assertFalse(os.path.exists(self.out), option)

    def launchers(self, side):
        """The run-stats.sh of the side's warm-up run and of its three measured runs."""
        folders = [os.path.join(self.out, "warm", f"{side}-1")]
        folders += [self.run_folder(side, n) for n in (1, 2, 3)]
        texts = []
        for folder in folders:
            with open(os.path.join(folder, "run-stats.sh"), encoding="utf-8") as f:
                texts.append(f.read())
        return texts

    def test_old_side_launcher(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        old_text = FAKE_RUN_STATS + "# the old side's launcher\n"
        launcher = self.write("old-run-stats.sh", old_text)
        # no override: the new side runs the repository's run-stats.sh, so its java is
        # a fake that only answers -version (and the new runs fail)
        new_home = self.fake_jdk("21")
        result, report = self.compare(old, new, "--old-run-stats", launcher,
                                      "--new-java", new_home, override=False)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr + report)
        self.assertIn("- old run-stats.sh: `old-run-stats.sh`", report)
        with open(os.path.join(HERE, "..", "..", "run-stats.sh"), encoding="utf-8") as f:
            repository_text = f.read()
        self.assertEqual(self.launchers("old"), [old_text] * 4)
        self.assertEqual(self.launchers("new"), [repository_text] * 4)

    def test_override_wins_over_the_old_side_launcher(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        launcher = self.write("old-run-stats.sh", "#!/bin/sh\nexit 1\n")
        result, report = self.compare(old, new, "--old-run-stats", launcher)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr + report)
        self.assertEqual(self.launchers("old"), [FAKE_RUN_STATS] * 4)
        self.assertEqual(self.launchers("new"), [FAKE_RUN_STATS] * 4)

    def test_old_side_launcher_that_is_no_file_stops_before_any_run(self):
        old = self.write("old.jar", "exit=0\npage=same text\n")
        new = self.write("new.jar", "exit=0\npage=same text\n")
        for launcher in (os.path.join(self.tmp, "absent"), self.cache):
            result, _ = self.compare(old, new, "--old-run-stats", launcher)
            self.assertEqual(result.returncode, 2, (launcher, result.stderr))
            self.assertIn("--old-run-stats", result.stderr)
            self.assertFalse(os.path.exists(self.out), launcher)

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
