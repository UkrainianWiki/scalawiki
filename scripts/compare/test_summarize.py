"""Unit tests of summarize.py: python3 -I -m unittest discover -s scripts/compare -p 'test_*.py'"""

import contextlib
import io
import os
import re
import shutil
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import summarize  # noqa: E402

FIXTURES = os.path.join(HERE, "fixtures")


def fixture(name):
    return os.path.join(FIXTURES, name)


class RunCopies:
    """Copies of fixture run folders in a temporary directory, edited for one test."""

    def __init__(self, test):
        self.tmp = tempfile.mkdtemp(prefix="compare-test-")
        test.addCleanup(shutil.rmtree, self.tmp)
        self.count = 0

    def copy(self, name):
        self.count += 1
        target = os.path.join(self.tmp, f"{name}-{self.count}")
        shutil.copytree(fixture(name), target)
        return target

    @staticmethod
    def replace(run, pattern, replacement):
        """Replace a regular expression in every file of the run folder."""
        for folder, _, files in os.walk(run):
            for file_name in files:
                path = os.path.join(folder, file_name)
                with open(path, encoding="utf-8") as f:
                    text = f.read()
                with open(path, "w", encoding="utf-8") as f:
                    f.write(re.sub(pattern, replacement, text))

    @staticmethod
    def append(run, rel, text):
        with open(os.path.join(run, rel), "a", encoding="utf-8") as f:
            f.write(text)


def run_main(argv):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        status = summarize.main(argv)
    return status, out.getvalue()


class SummarizeTest(unittest.TestCase):
    def test_reads_metrics(self):
        run = summarize.read_run(fixture("ok-old"))
        self.assertIsNone(run.failed)
        self.assertAlmostEqual(run.wall_s, 120.0)
        self.assertEqual(run.max_rss_mb, 1450)
        self.assertEqual(run.max_after_gc_mb, 610)
        self.assertEqual(run.heap_peak_mb, 820)
        self.assertEqual(run.gc_collections, 41)
        self.assertAlmostEqual(run.gc_s, 2.3)
        self.assertEqual(
            run.phases,
            {"Fetching monument lists": 12.5, "Fetching images": 61.0, "Generating reports": 30.2},
        )
        self.assertEqual(run.requests, {"commons.wikimedia.org": 214, "uk.wikipedia.org": 37})

    def test_median_of_runs(self):
        copies = RunCopies(self)
        runs = []
        for wall in ("1:40.00", "2:10.00", "1:50.00"):
            run = copies.copy("ok-old")
            copies.replace(run, r"\): 2:00\.00", f"): {wall}")
            runs.append(summarize.read_run(run))
        self.assertEqual([r.wall_s for r in runs], [100.0, 130.0, 110.0])
        self.assertAlmostEqual(summarize.median_run(runs).wall_s, 110.0)

    def test_within_budget(self):
        status, text = run_main(
            ["--scenario", "cached", "--old", fixture("ok-old"), "--new", fixture("ok-new")]
        )
        self.assertEqual(status, 0, text)
        self.assertIn("| wall time | 120.0 s | 127.2 s | +6.0 % |", text)
        self.assertNotIn("over budget", text)

    def test_over_budget(self):
        copies = RunCopies(self)
        new = copies.copy("ok-new")
        copies.replace(new, "max after GC 628 MB", "max after GC 659 MB")
        status, text = run_main(["--scenario", "cached", "--old", fixture("ok-old"), "--new", new])
        self.assertEqual(status, 2, text)
        row = [line for line in text.splitlines() if line.startswith("| max after GC |")]
        self.assertEqual(len(row), 1, text)
        self.assertIn("| 610 MB | 659 MB | +8.0 % |", row[0])
        self.assertIn("**over budget**", row[0])

    def test_extra_requests_allowed(self):
        copies = RunCopies(self)
        new = copies.copy("ok-new")
        extra = "".join(
            "2026-12-18 03:10:00.000 INFO  [pool-1-thread-3] org.scalawiki.MwBotImpl - "
            f"uk.wikipedia.org GET url: https://uk.wikipedia.org/w/api.php?action=query&n={i}\n"
            for i in range(3)
        )
        copies.append(new, os.path.join("logs", "scalawiki.log"), extra)
        args = ["--scenario", "cached", "--old", fixture("ok-old"), "--new", new]

        status, text = run_main(args)
        self.assertEqual(status, 2, text)
        self.assertIn("| requests to uk.wikipedia.org | 37 | 40 |", text)

        status, text = run_main(args + ["--allow-extra", "uk.wikipedia.org=3"])
        self.assertEqual(status, 0, text)

    def test_reads_cache_hits(self):
        run = summarize.read_run(fixture("ok-old"))
        # "cached {host} POST equivalent to:" (CachedBot): a hit, not a request
        self.assertEqual(run.cache_hits, {"commons.wikimedia.org": 1})
        self.assertNotIn("cached", run.requests)

    def test_cache_hits_reported_not_budgeted(self):
        status, text = run_main(
            ["--scenario", "cached", "--old", fixture("ok-old"), "--new", fixture("ok-new")]
        )
        self.assertEqual(status, 0, text)
        self.assertIn("| cache hits at commons.wikimedia.org | 1 | 1 | +0 | not budgeted |", text)

    def test_cache_removed(self):
        # The new build has no request cache: the old build's hit becomes a request.
        copies = RunCopies(self)
        new = copies.copy("ok-new")
        copies.replace(new, r"org\.scalawiki\.cache\.CachedBot - cached commons", "org.scalawiki.MwBotImpl - commons")
        args = ["--scenario", "cached", "--old", fixture("ok-old"), "--new", new]

        status, text = run_main(args)
        self.assertEqual(status, 2, text)

        status, text = run_main(args + ["--cache-removed"])
        self.assertEqual(status, 0, text)
        self.assertIn("ok (allowed +1: old cache hits)", text)
        self.assertIn("cache removed", text)

    def test_failed_run(self):
        status, text = run_main(
            ["--scenario", "cached", "--old", fixture("ok-old"), "--new", fixture("failed-exit")]
        )
        self.assertEqual(status, 1, text)
        self.assertIn("run failed (exit 1)", text)
        # its numbers (45 s, max after GC 300 MB) are never shown
        self.assertNotIn("45.0 s", text)
        self.assertNotIn("300 MB", text)
        self.assertNotIn("| wall time |", text)

    def test_oom_run(self):
        run = summarize.read_run(fixture("oom"))
        self.assertIn("out of memory", run.failed)
        status, text = run_main(
            ["--scenario", "cached", "--old", fixture("ok-old"), "--new", fixture("oom")]
        )
        self.assertEqual(status, 1, text)
        self.assertIn("out of memory", text)
        self.assertNotIn("| wall time |", text)

    def test_failed_warm_up_run(self):
        # the warm-up run is not measured, but a failed one fails the scenario
        status, text = run_main(
            ["--scenario", "cached", "--old", fixture("ok-old"), "--new", fixture("ok-new"),
             "--warm", fixture("ok-old"), fixture("oom")]
        )
        self.assertEqual(status, 1, text)
        self.assertIn("warm-up", text)
        self.assertIn("out of memory", text)
        self.assertNotIn("| wall time |", text)
        self.assertNotIn("Within budget", text)

    def test_ok_warm_up_runs(self):
        status, text = run_main(
            ["--scenario", "cached", "--old", fixture("ok-old"), "--new", fixture("ok-new"),
             "--warm", fixture("ok-old"), fixture("ok-new")]
        )
        self.assertNotEqual(status, 1, text)
        self.assertIn("| wall time |", text)


if __name__ == "__main__":
    unittest.main()
