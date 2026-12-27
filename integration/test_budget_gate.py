import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from benchmark import JAVA
from benchmark_runtime_pair import collect, engines, schedule


class BudgetGateTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def record(self, candidate, *, control=100, allocated=16, profile="standard", selection="defaults"):
        def launch(path, method, target, settings, **case):
            side, engine = path
            time = 100 if side == "before" else (control if engine in ("lite", "full") else candidate)
            if isinstance(time, list):
                time = time[int(target.parent.name) % len(time)]
            count = allocated if side == "after" and engine == "reflekt" else 16
            _, warmups, iterations, _, _ = settings
            duration = "1 s" if profile == "standard" else "100 ms"
            entry = dict(benchmark=method, mode="avgt", forks=1, threads=1, jvmArgs=JAVA[1:], jmhVersion="1.37",
                         jdkVersion="17", vmName="OpenJDK", vmVersion="17.0.1",
                         warmupIterations=warmups, measurementIterations=iterations,
                         warmupBatchSize=1, measurementBatchSize=1, warmupTime=duration, measurementTime=duration,
                         primaryMetric={"rawData": [[time] * iterations], "scoreUnit": "ns/op"},
                         secondaryMetrics={"gc.alloc.rate.norm": {"rawData": [[count] * iterations],
                                                                  "scoreUnit": "B/op"}})
            if case:
                entry["threads"] = case["threads"]
                if "count" in case:
                    entry["params"] = {"count": str(case["count"])}
            target.write_text(json.dumps([entry]))
            return [entry]

        suites = (selection,) if selection in ("misses", "generic", "handles") else ("api", "dispatch")
        for suite in (("cache",) if selection.startswith("cache-") else suites):
            tested = engines(suite, selection)
            paths = {side: {engine: (side, engine) for engine in tested} for side in ("before", "after")}
            runs = {side: dict(revision=side, suite=suite, profile=profile, platform="Linux", java="jdk",
                               workload=dict(sha256="identical", kotlin="2.5.0", origin="fixture"),
                               artifacts={engine: {"jars": {"kotlin-stdlib-2.5.0.jar": 10}} for engine in tested})
                    for side in paths}
            def start(path, _):
                side, engine = path
                time = 100 if side == "before" or engine in ("lite", "full") else candidate
                return dict(firstUseMs=time, wallMs=time + 20)
            folders = {side: self.root / side / suite for side in paths}
            for folder in folders.values():
                folder.mkdir(parents=True, exist_ok=True)
            with patch("benchmark_runtime_pair.run_jmh", side_effect=launch), \
                    patch("benchmark_runtime_pair.first_use", side_effect=start):
                collect(paths, folders, runs, suite, profile, "same-audit", selection=selection)

    def compare(self, *, profile="standard", require=True, selection="defaults"):
        return subprocess.run([sys.executable, Path(__file__).with_name("compare_budgets.py"), self.root,
                               "--selection", selection, "--before", "before", "--after", "after",
                               "--profile", profile, *(["--require-met"] if require else [])],
                              text=True, capture_output=True)

    def test_acceptance_balances_first_revision_for_each_standard_workload(self):
        for suite, selection, forks in (
            ("api", None, 4), ("dispatch", None, 4), ("dispatch", "focus", 12),
            ("api", "construction", 12), ("cache", "cache-1", 12), ("cache", "cache-1024", 12),
        ):
            with self.subTest(suite=suite, selection=selection):
                order = schedule(suite, "standard", selection=selection)["warm"]
                self.assertEqual(forks, len(order))
                for engine, name, _ in order[0]:
                    first = [side for row in order for e, op, side in row if e == engine and name == op]
                    self.assertEqual(first.count("before"), forks // 2)
                    self.assertEqual(first.count("after"), forks // 2)

    def test_cache_regression_fails_the_same_gate_as_literal_and_dynamic_lookups(self):
        # Scale the observed 5.62 -> 21.23 ns regression to the fixture's 100 ns baseline.
        self.record(100 * 21.23 / 5.62, selection="cache-1")
        result = self.compare(selection="cache-1")
        self.assertIn("Unmet cache-1 budgets", result.stderr)
        data = json.loads((self.root / "budget-status.json").read_text())
        self.assertFalse(data["met"])
        self.assertEqual(18, data["checked"])
        self.assertEqual(9, data["counts"]["missed"])
        for engine in ("reflekt", "reflektLite", "reflektFull"):
            for threads in (1, 4, 16):
                self.assertIn(f"cache · {engine} invokePair-1-{threads}",
                              {item["metric"] for item in data["blockers"]})

    def test_unindexed_lookup_regression_is_a_blocking_result_for_each_adapter(self):
        self.record(100 * 46.71 / 15.70, selection="misses")
        result = self.compare(selection="misses")
        self.assertIn("Unmet misses budgets", result.stderr)
        output = (self.root / "summary.md").read_text()
        for engine in ("reflektFull", "reflektLite"):
            for name in ("jdk-1", "jdk-16", "kotlin-1", "kotlin-16"):
                self.assertIn(f"misses · {engine} {name}", output)
        self.assertNotIn("misses · reflekt jdk", output)
        self.assertFalse((self.root / "after" / "misses" / "jmh-reflekt.json").exists())

    def test_isolated_handle_and_generic_regressions_cannot_hide_behind_faster_cold_starts(self):
        for suite in ("generic", "handles", "misses"):
            with self.subTest(suite=suite):
                self.record(100, selection=suite)
                passing = self.compare(selection=suite)
                self.assertEqual(0, passing.returncode, passing.stderr)
                self.record(106, selection=suite)
                blocked = self.compare(selection=suite)
                self.assertNotEqual(0, blocked.returncode)
                self.assertIn(f"Unmet {suite} budgets", blocked.stderr)

    def test_cache_count_is_required_in_the_forks_and_combined_entries(self):
        self.record(101, selection="cache-32")
        result = self.compare(selection="cache-32")
        self.assertEqual(0, result.returncode, result.stderr)
        for file in ("forks/6/full-invokePair-32-4.json", "jmh-reflekt.json"):
            sample = self.root / "after" / "cache" / file
            original = sample.read_text()
            rows = json.loads(original)
            rows[0]["params"]["count"] = "1024"
            sample.write_text(json.dumps(rows))
            try:
                self.assertNotEqual(0, self.compare(selection="cache-32").returncode)
            finally:
                sample.write_text(original)
        self.assertNotEqual(0, self.compare(selection="cache-256").returncode)

    def test_startup_has_independent_fresh_jvms_and_requires_the_control_timings(self):
        self.record(106, selection="startup")
        outcome = self.compare(selection="startup")
        self.assertIn("Unmet startup budgets", outcome.stderr)
        decision = json.loads((self.root / "budget-status.json").read_text())
        self.assertEqual({"missed": 6}, decision["counts"])
        self.assertEqual(0, len(list(self.root.rglob("forks"))))
        summary = (self.root / "summary.md").read_text()
        self.assertIn("Fresh JVM", summary)
        self.assertNotIn("warm calls and JMH GC only", summary)
        file = self.root / "before" / "api" / "measurements.json"
        data = json.loads(file.read_text())
        self.assertEqual(120, len(data["cold"]["full"]))
        for key in ("firstUseMs", "wallMs"):
            with self.subTest(key=key):
                row = data["cold"]["full"][23]
                row[key], old = 0, row[key]
                file.write_text(json.dumps(data))
                self.assertNotEqual(0, self.compare(selection="startup", require=False).returncode)
                row[key] = old

    def test_limit_is_inclusive_and_applies_to_the_selected_workload_only(self):
        self.record(105)
        result = self.compare()
        self.assertEqual(result.returncode, 0, result.stderr)
        decision = json.loads((self.root / "budget-status.json").read_text())
        self.assertEqual(("defaults", 12, True), (decision["scope"], decision["checked"], decision["met"]))
        self.assertEqual([], decision["blockers"])
        rows = json.loads((self.root / "budgets.json").read_text())
        self.assertEqual({"ns/op", "B/op"}, {row["unit"] for row in rows})
        for row in rows:
            self.assertEqual([0, 0], row["interval"])
            if row["unit"] == "ns/op":
                self.assertEqual(1, len(row["controls"]))
                self.assertIn("lite" if "reflektLite" in row["metric"] else "full", row["controls"][0]["metric"])

    def test_regressions_and_control_drift_surface_in_both_outputs_before_exit(self):
        self.record(106, control=106, allocated=16.000001)
        result = self.compare()
        self.assertEqual(result.returncode, 1, result.stderr)
        decision = json.loads((self.root / "budget-status.json").read_text())
        self.assertFalse(decision["met"])
        self.assertEqual({"incomparable": 6, "met": 4, "missed": 2}, decision["counts"])
        self.assertEqual(8, len(decision["blockers"]))
        summary = (self.root / "summary.md").read_text()
        self.assertIn("api · reflekt invokeDefault (JMH GC)", summary)
        self.assertIn("incomparable", summary)
        self.assertEqual(self.compare(require=False).returncode, 0)
        self.assertEqual(decision, json.loads((self.root / "budget-status.json").read_text()))

    def test_noise_and_previews_never_certify_the_budget(self):
        for profile in ("standard", "smoke"):
            with self.subTest(profile=profile):
                self.record([94, 116], profile=profile)
                result = self.compare(profile=profile)
                self.assertEqual(result.returncode, 1, result.stderr)
                counts = json.loads((self.root / "budget-status.json").read_text())["counts"]
                self.assertEqual(6 if profile == "standard" else 12, counts.get(
                    "uncertain" if profile == "standard" else "preview"))

    def test_selections_verify_the_raw_runs_before_reporting(self):
        self.record(106)
        after = self.root / "after/dispatch"
        path = after / "measurements.json"
        original = path.read_text()
        for change in ({"runtimePair": "different"}, {"schedule": {}}, {"profile": "smoke"}):
            with self.subTest(change=change):
                path.write_text(json.dumps(dict(json.loads(original), **change)))
                self.assertNotEqual(self.compare(require=False).returncode, 0)
                self.assertFalse((self.root / "budget-status.json").exists())
        path.write_text(original)
        self.assertEqual(self.compare(require=False).returncode, 0)
        self.assertEqual(6, json.loads((self.root / "budget-status.json").read_text())["counts"]["missed"])
        raw = after / "forks/11/reflekt-invokeDefault.json"
        data = json.loads(raw.read_text())
        data[0]["primaryMetric"]["rawData"][0][3] += 1
        raw.write_text(json.dumps(data))
        self.assertIn("raw forks", self.compare(require=False).stderr)
        self.assertFalse((self.root / "budget-status.json").exists())
