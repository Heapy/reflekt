import json
from functools import partial
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from benchmark import API, JAVA, run_jmh
from benchmark_heterogeneous import SHARDS, SUITE, install, main, read_sample, recorded_trial, summarize, verify_route, verify_setup
from benchmark_runtime_pair import CLASSES, ORIGINAL, SIDES, collect, matrix_bytecode, schedule
from benchmark_workload import require_same

HARNESS = ("\n\n findAndInvoke_AverageTime()\nHeterogeneous_jmhType.findAndInvoke:\n"
           "InfraControl.isLastIteration:\nHeterogeneous_jmhType.record:\n\n"
           "Heterogeneous_jmhType _jmh_tryInit_fixture()\nHeterogeneous_jmhType.setup:")
ROUTE = ("public int findAndInvoke();\nperf/Route.findAndInvoke:\n\n"
         "public final int findAndInvoke(int);\nClassOperationsKt.indexedMemberTarget: KCallable.call:")


class HeterogeneousTest(unittest.TestCase):
    def setUp(self):
        area = tempfile.TemporaryDirectory()
        self.addCleanup(area.cleanup)
        self.folder = Path(area.name)

    def test_interleaves_twelve_pairs_per_class_count_with_all_controls(self):
        self.assertIn("heterogeneous", CLASSES, "The receiver matrix only times invokePair")
        self.assertCountEqual(("full", "lite", "reflekt", "reflektFull", "reflektLite"), API)
        self.assertEqual({"small": (1, 2, 32, 128), "large": (256, 512, 1024)}, SHARDS)
        names = {f"findAndInvoke-{n}" for n in (1, 2, 32, 128, 256, 512, 1024)}
        for selection in (None, *(tuple(f"findAndInvoke-{n}" for n in group) for group in SHARDS.values())):
            plan = schedule("heterogeneous", "standard", selection=selection)
            self.assertEqual([], plan["cold"])
            self.assertEqual(12, len(plan["warm"]))
            for index, batch in enumerate(plan["warm"]):
                self.assertCountEqual(((engine, name) for name in selection or names for engine in API),
                                      ((engine, name) for engine, name, _ in batch))
                for offset in range(0, len(batch), len(API)):
                    cohort = batch[offset:offset + len(API)]
                    self.assertEqual(1, len({(name, first) for _, name, first in cohort}))
                if index:
                    prior = {name: first for _, name, first in plan["warm"][index-1]}
                    self.assertTrue(all(first != prior[name] for _, name, first in batch))

    def test_incomplete_or_duplicate_cases_fail_before_timing(self):
        for bad in ((), ("findAndInvoke-3",), ("findAndInvoke-32",) * 2, ("invokePair-32-1",)):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                schedule(SUITE, "standard", selection=bad)

    def test_no_trial_allows_a_dirty_checkout(self):
        args = ["heterogeneous", "--output", str(self.folder), "--classvalue"]
        with patch("sys.argv", args), patch("benchmark_heterogeneous.inputs", return_value={"dirty": True}), \
                patch("benchmark_heterogeneous.collect") as measure, self.assertRaisesRegex(ValueError, "clean"):
            main()
        measure.assert_not_called()

    def test_sample_file_does_not_change_fork_settings(self):
        target = self.folder / "result.json"
        target.write_text("[]")
        env = {"REFLEKT_SLOT_SAMPLE": str(self.folder / "one.slots")}
        with patch("benchmark.subprocess.run") as launch:
            run_jmh("app", "perf.Heterogeneous.findAndInvoke", target, (1, 4, 6, "1s", 0), count=2, env=env)
        command = launch.call_args.args[0]
        self.assertEqual(JAVA, command[:len(JAVA)])
        self.assertEqual(env, launch.call_args.kwargs["env"])
        self.assertIn("count=2", command)
        self.assertNotIn(env["REFLEKT_SLOT_SAMPLE"], command)

    def test_refuses_unrelated_or_changed_historical_workload(self):
        projects = {key: self.folder / key for key in SIDES}
        for key, project in projects.items():
            path = project / "api-benchmarks/src/dispatch/kotlin/perf/Route.kt"
            path.parent.mkdir(parents=True)
            path.write_text(key)
            (project / "settings.gradle.kts").write_text(
                'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")')
        info = {"before": {"revision": "other", "published": {"runtime": {}}},
                "after": {"published": {"reflekt-core": {}}}}
        with self.assertRaisesRegex(ValueError, "baseline"):
            install(projects, info)
        info["before"]["revision"] = ORIGINAL
        with self.assertRaisesRegex(ValueError, "Different workload"):
            install(projects, info)

    def test_collision_needs_two_types_one_slot_and_the_expected_cache(self):
        path = self.folder / "pair.slots"
        for evidence in ("classes=1 slots=1 index=local", "classes=2 slots=2 index=local",
                         "classes=2 slots=1 index=classvalue", "classes=2 slots=1 index=absent",
                         "classes=2 slots=1 index=local\nextra"):
            path.write_text(evidence + "\n")
            with self.subTest(evidence=evidence), self.assertRaisesRegex(ValueError, "collision"):
                read_sample(path, 2, "local")
        path.write_text("classes=2 slots=1 index=local\n")
        self.assertEqual(1, read_sample(path, 2, "local"))
        with patch("benchmark_heterogeneous.run_jmh") as launcher, self.assertRaisesRegex(ValueError, "Stale"):
            recorded_trial({"test": "local"}, "test", "method", path.with_suffix(".json"), (), count=2, threads=1)
        launcher.assert_not_called()

    def test_setup_requires_the_same_report_hook_as_each_fork(self):
        success = subprocess.CompletedProcess([], 0, "classes=2 slots=1 index=local\n", "")
        with patch("benchmark_heterogeneous.subprocess.run", return_value=success):
            with self.assertRaisesRegex(ValueError, "collision"):
                verify_setup("test", 2, "reflekt", "local", self.folder)

    def test_cached_lookup_and_wrong_adapter_cannot_substitute_for_find_and_invoke(self):
        code = ROUTE + HARNESS
        with patch("benchmark_heterogeneous.subprocess.check_output", return_value=code):
            verify_route("test", "reflekt", self.folder)
        for before, after in (("Route.findAndInvoke:", "Route.invoke:"), ("indexedMemberTarget:", "liteSingleMember:"),
                              ("KCallable.call:", ""), ("indexedMemberTarget:", "indexedSingleMember:")):
            with self.subTest(before=before), patch("benchmark_heterogeneous.subprocess.check_output",
                                                    return_value=code.replace(before, after)):
                with self.assertRaisesRegex(ValueError, "fresh member lookup"):
                    verify_route("test", "reflekt", self.folder)

    def test_setup_and_record_must_run_once_per_trial_even_when_both_harnesses_match(self):
        for marker in ("_jmh_tryInit_", ".setup:", ".record:", "InfraControl.isLastIteration:"):
            with self.subTest(marker=marker), patch("benchmark_heterogeneous.subprocess.check_output",
                                                    return_value=ROUTE + HARNESS.replace(marker, "")):
                with self.assertRaisesRegex(ValueError, "trial"):
                    verify_route("test", "reflekt", self.folder)

    def test_compiled_controls_and_harness_are_pinned(self):
        workload, route, fixture = "perf/Handler23.class", "perf/Route.class", "perf/Heterogeneous.class"
        harness = "perf/jmh_generated/Heterogeneous_findAndInvoke_jmhTest.class"
        for engine, changed in (("full", workload), ("lite", route), ("reflektFull", fixture),
                                ("reflektLite", harness), ("reflekt", harness)):
            digests = {}
            for key in SIDES:
                path = self.folder / f"{key}.jar"
                with ZipFile(path, "w") as archive:
                    for entry in (workload, route, fixture, harness):
                        archive.writestr(entry, b"changed" if entry == changed and key == "after" else b"same")
                digests[key] = matrix_bytecode(str(path), SUITE, engine)
            with self.subTest(engine=engine), self.assertRaisesRegex(ValueError, "Different workload"):
                require_same(digests)

    def test_summary_reads_twelve_fork_files_and_rejects_relabelled_counts(self):
        selection = ("findAndInvoke-128",)
        folders = {key: self.folder / key / SUITE for key in SIDES}
        paths = {key: {engine: key + "/" + engine for engine in API} for key in SIDES}
        reports = {key: {"revision": key, "published": {"runtime": {}}} for key in SIDES}
        owners = {key + "/" + engine: "local" if key == "after" and engine.startswith("reflekt") else "absent"
                  for engine in API for key in SIDES}

        def fake(cp, benchmark, destination, settings, *, threads, count, env):
            self.assertEqual(("perf.Heterogeneous.findAndInvoke", (1, 4, 6, "1s"), 1, 128),
                             (benchmark, settings[:4], threads, count))
            base = int(destination.parent.name) + (2 if cp.startswith("after/") else 1)
            Path(env["REFLEKT_SLOT_SAMPLE"]).write_text(f"classes=128 slots={80 + base % 2} index={owners[cp]}\n")
            result = dict(benchmark=benchmark, jmhVersion="1.37", mode="avgt", forks=1, threads=threads,
                          jvmArgs=JAVA[1:], params={"count": str(count)}, warmupIterations=4,
                          measurementIterations=6, warmupBatchSize=1, measurementBatchSize=1,
                          warmupTime="1 s", measurementTime="1 s",
                          primaryMetric={"rawData": [[base] * 6], "scoreUnit": "ns/op"},
                          secondaryMetrics={"gc.alloc.rate.norm": {"rawData": [[0] * 6], "scoreUnit": "B/op"}})
            destination.write_text(json.dumps([result]))
            return [result]

        with patch("benchmark_heterogeneous.run_jmh", side_effect=fake) as calls:
            collect(paths, folders, reports, SUITE, "standard", "audit", selection=selection,
                    runner=partial(recorded_trial, owners))
        self.assertEqual(12 * 2 * len(API), calls.call_count)
        summarize(self.folder, reports, selection, "standard")
        self.assertEqual(len(API), (self.folder / "summary.md").read_text().count("[1.000, 1.000]"))
        self.assertEqual(len(API), (self.folder / "summary.md").read_text().count("80–81 → 80–81"))
        raw = folders["after"] / "forks/11/lite-findAndInvoke-128.json"
        slots = raw.with_suffix(".slots")
        valid = slots.read_text()
        slots.write_text(valid.replace("absent", "local"))
        with self.assertRaisesRegex(ValueError, "index"):
            summarize(self.folder, reports, selection, "standard")
        slots.write_text(valid)
        raw.write_text(raw.read_text().replace('"128"', '"32"'))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize(self.folder, reports, selection, "standard")
