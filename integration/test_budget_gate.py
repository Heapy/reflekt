from contextlib import nullcontext
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from benchmark import JAVA
from benchmark_runtime_pair import collect, engines, schedule
from compare_budgets import compare, decision, read_run


ORIGINAL_MISSES = "2f0fb2188ca6f57836c119715ca53e82ebf6ff75eeb30d3292bb756fcde14787"
PLATFORM_MISSES = "9a4464b91812f45297c52778285465a5eea05db3510bf94c58c068f094277f92"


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
                               workload=dict(sha256="a" * 64, kotlin="2.5.0", origin="fixture"),
                               artifacts={engine: {"jars": {"kotlin-stdlib-2.5.0.jar": 10}} for engine in tested})
                    for side in paths}
            def start(path, _):
                side, engine = path
                time = 100 if side == "before" or engine in ("lite", "full") else candidate
                return dict(firstUseMs=time, wallMs=time + 20)
            folders = {side: self.root / side / suite for side in paths}
            for folder in folders.values():
                folder.mkdir(parents=True, exist_ok=True)
            # Preserve the published protocol 4 JMH-only fixture and its exact historical budget counts.
            legacy = patch("benchmark_runtime_pair.current_protocol", return_value=4) if suite == "cache" else nullcontext()
            with legacy, patch("benchmark_runtime_pair.run_jmh", side_effect=launch), \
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
            for name in ("jdk-1", "jdk-16", "kotlin-1", "kotlin-16", "platform-1", "platform-16"):
                self.assertIn(f"misses · {engine} {name}", output)
        self.assertNotIn("misses · reflekt jdk", output)
        self.assertFalse((self.root / "after" / "misses" / "jmh-reflekt.json").exists())

    def miss_history(self, protocol, digest, *, platform):
        self.record(100, selection="misses")
        for side in ("before", "after"):
            folder = self.root / side / "misses"
            path = folder / "measurements.json"
            data = json.loads(path.read_text())
            data["startupProtocol"] = protocol
            data["workload"]["sha256"] = digest
            if not platform:
                # Model a complete old archive, including its independently pinned order.
                data["schedule"] = schedule("misses", "standard", 4, selection="misses")
                for engine, cases in data["warm"].items():
                    for target in ("platform-1", "platform-16"):
                        del cases[target]
                    combined = folder / f"jmh-{engine}.json"
                    rows = json.loads(combined.read_text())
                    combined.write_text(json.dumps([r for r in rows if not r["benchmark"].endswith(".platform")]))
                for entry in folder.glob("forks/*/*-platform-*.json"):
                    entry.unlink()
            path.write_text(json.dumps(data))

    def replay_misses(self):
        return compare(self.root, "before", "after", "standard", selection="misses")

    def test_both_published_protocol_four_layouts_replay_without_changing_their_scope(self):
        for digest, platform, expected in ((ORIGINAL_MISSES, False, 16), (PLATFORM_MISSES, True, 24)):
            with self.subTest(platform=platform):
                self.miss_history(4, digest, platform=platform)
                self.assertEqual(expected, self.replay_misses()["checked"])
                rows = json.loads((self.root / "budgets.json").read_text())
                self.assertEqual(platform, any("platform" in row["metric"] for row in rows))

    def test_truncating_every_platform_row_cannot_downgrade_a_new_run(self):
        for protocol, digest in ((4, PLATFORM_MISSES), (5, PLATFORM_MISSES), (5, "a" * 64)):
            with self.subTest(protocol=protocol, digest=digest):
                self.miss_history(protocol, digest, platform=False)
                with self.assertRaises(ValueError):
                    self.replay_misses()

    def test_digest_conflicts_are_rejected_on_their_own_even_when_the_two_sides_match(self):
        first_fixture = "5995c10d6d94195a2f97e704a88f1ce1d747647c731e52512956aa98560da607"
        for protocol, digest in ((4, "a" * 64), (5, "invalid"), (5, ORIGINAL_MISSES), (5, first_fixture)):
            with self.subTest(protocol=protocol, digest=digest):
                self.miss_history(protocol, digest, platform=True)
                with self.assertRaisesRegex(ValueError, "workload"):
                    self.replay_misses()

    def test_misses_reject_corrupt_provenance_schedule_summary_and_extra_fork(self):
        self.miss_history(4, PLATFORM_MISSES, platform=True)
        path = self.root / "after/misses/measurements.json"
        original = path.read_text()
        for defect in ("hash", "order", "missing", "extra", "engine", "version", "mixed"):
            with self.subTest(defect=defect):
                data = json.loads(original)
                if defect == "hash":
                    data["workload"]["sha256"] = ORIGINAL_MISSES
                elif defect == "order":
                    data["schedule"]["warm"][0].reverse()
                elif defect == "missing":
                    del data["warm"]["lite"]["platform-16"]
                elif defect == "extra":
                    data["warm"]["full"]["bogus"] = {}
                elif defect == "engine":
                    data["cold"]["reflekt"] = []
                elif defect == "version":
                    data["startupProtocol"] = 4.0
                else:
                    data["startupProtocol"] = 5
                path.write_text(json.dumps(data))
                with self.assertRaises(ValueError):
                    if defect == "mixed":
                        self.replay_misses()
                    else:
                        read_run(self.root / "after", "after", "standard", selection="misses")
        path.write_text(original)
        self.assertEqual(24, self.replay_misses()["checked"])
        (path.parent / "forks/0/full-jdk-8.json").write_text("[]")
        with self.assertRaises(ValueError):
            self.replay_misses()
        self.assertFalse((self.root / "budget-status.json").exists())

    def test_isolated_handle_and_generic_regressions_cannot_hide_behind_faster_cold_starts(self):
        for suite in ("generic", "handles", "misses"):
            with self.subTest(suite=suite):
                self.record(100, selection=suite)
                passing = self.compare(selection=suite, require=suite != "handles")
                self.assertEqual(0, passing.returncode, passing.stderr)
                self.record(106, selection=suite)
                blocked = self.compare(selection=suite)
                self.assertNotEqual(0, blocked.returncode)
                self.assertIn(f"Unmet {suite} budgets", blocked.stderr)
                self.assertGreater(json.loads((self.root / "budget-status.json").read_text())["counts"]["missed"], 0)

    def test_cache_probe_cannot_be_silently_discarded_by_downgrading_the_protocol(self):
        self.record(100, selection="cache-32")
        self.assertEqual(0, self.compare(selection="cache-32", require=False).returncode)
        sample = self.root / "after" / "cache" / "forks" / "0" / "reflekt-invokePair-32-4.mx"
        sample.write_text("orphaned samples")
        self.assertNotEqual(0, self.compare(selection="cache-32", require=False).returncode)

    def test_cache_order_receipts_cannot_be_silently_discarded(self):
        self.record(100, selection="cache-32")
        self.assertEqual(0, self.compare(selection="cache-32", require=False).returncode)
        (self.root / "after/cache/reflekt.order").write_text("wrong application, wrong cursor")
        self.assertNotEqual(0, self.compare(selection="cache-32", require=False).returncode)

    def test_jmh_only_cache_and_handles_are_history_not_current_acceptance(self):
        for selection in ("cache-32", "handles"):
            with self.subTest(selection=selection):
                self.record(100, selection=selection)
                self.assertEqual(0, self.compare(selection=selection, require=False).returncode)
                outcome = json.loads((self.root / "budget-status.json").read_text())
                self.assertFalse(outcome["met"])
                self.assertEqual(outcome["checked"], outcome["counts"]["met"])
                self.assertEqual((4, "missing"), (outcome["startupProtocol"], outcome["callerAllocation"]))
                self.assertEqual(["missing caller allocation"], [b["reason"] for b in outcome["blockers"]])
                self.assertIn("missing caller allocation", (self.root / "summary.md").read_text())
                self.assertEqual(1, self.compare(selection=selection).returncode)
                self.assertEqual(outcome, json.loads((self.root / "budget-status.json").read_text()))

    def test_only_complete_caller_coverage_qualifies_for_acceptance(self):
        rows = [dict(metric=name, unit="ns/op", verdict="met", budget="+5%") for name in ("a", "b")]
        rows += [dict(r, unit="B/op", source="ThreadMXBean", budget="+0") for r in rows]
        for scope, protocol in (("cache-32", 7), ("cache-32", 8), ("handles", 7)):
            def result(entries):
                return decision(entries, "before", "after", "standard", scope, protocol=protocol)
            self.assertTrue(result(rows)["met"])
            self.assertEqual("verified", result(rows)["callerAllocation"])
            for bad in (rows[:-1], [*rows[:-1], rows[-2]]):
                self.assertFalse(result(bad)["met"])

    def test_cache_count_is_required_in_the_forks_and_combined_entries(self):
        self.record(101, selection="cache-32")
        result = self.compare(selection="cache-32", require=False)
        self.assertEqual(0, result.returncode, result.stderr)
        for file in ("forks/6/full-invokePair-32-4.json", "jmh-reflekt.json"):
            sample = self.root / "after" / "cache" / file
            original = sample.read_text()
            rows = json.loads(original)
            rows[0]["params"]["count"] = "1024"
            sample.write_text(json.dumps(rows))
            try:
                self.assertNotEqual(0, self.compare(selection="cache-32", require=False).returncode)
            finally:
                sample.write_text(original)
        self.assertNotEqual(0, self.compare(selection="cache-256", require=False).returncode)

    def test_startup_rejects_relabelled_or_truncated_archives(self):
        self.record(100, selection="startup")
        folder = self.root / "before"
        target = folder / "api" / "measurements.json"
        original = json.loads(target.read_text())
        self.assertEqual(6, original["startupProtocol"])
        self.assertEqual(480, len(original["cold"]["full"]))
        for defect in ("old", "short", "rounds", "mixed"):
            with self.subTest(defect=defect):
                data = json.loads(json.dumps(original))
                if defect in ("short", "mixed"):
                    for engine in data["cold"]:
                        data["cold"][engine] = data["cold"][engine][:120]
                if defect in ("old", "mixed"):
                    data["startupProtocol"] = 4
                if defect in ("rounds", "mixed"):
                    data["schedule"]["cold"] = data["schedule"]["cold"][:120]
                    data["settings"][-1] = 120
                target.write_text(json.dumps(data))
                with self.assertRaises(ValueError):
                    read_run(folder, "before", "standard", selection="startup")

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
        self.assertEqual(480, len(data["cold"]["full"]))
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
