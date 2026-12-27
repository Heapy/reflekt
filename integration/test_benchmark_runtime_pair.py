import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from benchmark import API, JAVA, PROFILES
from benchmark_misses import install_misses, verify_miss_controls, without_fallback
from benchmark_runtime_pair import collect, prepare, schedule, summarize_pair, validate_entry
from benchmark_workload import dependencies, workload
from compare_budgets import assess_controls, margin, read_run, report
from export_benchmarks import OPERATIONS


def measurement(name, result=10.0):
    return dict(benchmark=name, mode="avgt", forks=1, threads=1, jvmArgs=JAVA[1:], jmhVersion="1.37",
                warmupIterations=1, measurementIterations=1, warmupBatchSize=1, measurementBatchSize=1,
                warmupTime="100 ms", measurementTime="100 ms",
                primaryMetric={"rawData": [[result]], "scoreUnit": "ns/op"},
                secondaryMetrics={"gc.alloc.rate.norm": {"rawData": [[1]], "scoreUnit": "B/op"}})


class RuntimePairTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.projects = {key: self.root / key for key in ("before", "after")}
        for folder in self.projects.values():
            folder.mkdir()
            (folder / "settings.gradle.kts").write_text(
                'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")\n')
            for source in ("main", "dispatch"):
                (folder / f"api-benchmarks/src/{source}/kotlin/perf").mkdir(parents=True)
            self.source(folder).write_text("fun invoke() = 1")

    def source(self, folder):
        return folder / "api-benchmarks/src/main/kotlin/perf/Workload.kt"

    def test_rounds_balance_every_method_and_control(self):
        for suite in ("api", "dispatch"):
            for phase, rounds in schedule(suite, "standard").items():
                operations = {"firstUse"} if phase == "cold" else OPERATIONS[suite]
                self.assertEqual(120 if phase == "cold" else 3, len(rounds))
                if phase == "cold":
                    for engine in API:
                        self.assertEqual(60, sum(e == engine and first == "before"
                                                 for batch in rounds for e, _, first in batch))
                for i, current in enumerate(rounds):
                    self.assertCountEqual([(e, n) for e, n, _ in current], [(e, n) for e in API for n in operations])
                    for j in range(0, len(current), len(API)):
                        self.assertEqual(1, len({(n, first) for _, n, first in current[j:j + len(API)]}))
                    if i:
                        previous = {(e, n): side for e, n, side in rounds[i - 1]}
                        for engine, name, first in current:
                            self.assertEqual({"before", "after"}, {first, previous[engine, name]})

    def test_startup_protocol_keeps_archived_rounds_replayable(self):
        for suite in ("api", "dispatch"):
            self.assertEqual(21, len(schedule(suite, "standard", 1)["cold"]))
            self.assertEqual(7, len(schedule(suite, "quick")["cold"]))
            with self.assertRaisesRegex(ValueError, "protocol"):
                schedule(suite, "standard", -1)

    def test_cache_pairs_cover_all_receiver_counts_and_threads_in_each_fork(self):
        plan = schedule("cache", "standard")
        self.assertEqual([], plan["cold"])
        self.assertEqual(3, len(plan["warm"]))
        for row in plan["warm"]:
            self.assertCountEqual([(e, n) for e, n, _ in row],
                [(engine, f"invokePair-{count}-{threads}") for count in (1, 32, 256, 1024)
                 for threads in (1, 4, 16) for engine in ("full", "lite", "reflekt", "reflektLite")])

    def test_miss_pairs_preserve_both_fallback_targets_and_unchanged_controls(self):
        engines = ("full", "reflektFull", "lite", "reflektLite")
        cases = [(engine, f"{target}-{threads}") for target in ("jdk", "kotlin")
                 for threads in (1, 16) for engine in engines]
        plan = schedule("misses", "standard")
        self.assertEqual([], plan["cold"])
        self.assertEqual(3, len(plan["warm"]))
        for row in plan["warm"]:
            self.assertCountEqual([(e, n) for e, n, _ in row], cases)
        paths = {side: {engine: side + engine for engine in engines} for side in self.projects}
        folders = {side: folder / "misses" for side, folder in self.projects.items()}
        runs = {side: {"revision": side} for side in folders}

        def launch(path, benchmark, target, settings, *, threads):
            entries = [dict(measurement(benchmark), threads=threads)]
            target.write_text(json.dumps(entries))
            return entries

        with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh:
            collect(paths, folders, runs, "misses", "smoke", "audit")
        self.assertEqual(2 * len(cases), jmh.call_count)
        summarize_pair(self.root, "smoke", runs, "misses")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## jdk, 16 threads", summary)
        self.assertIn("## kotlin, 1 thread", summary)
        self.assertEqual(4, summary.count("| reflektFull |"))
        raw = folders["after"] / "forks/0/reflektFull-jdk-16.json"
        entry, = json.loads(raw.read_text())
        self.assertEqual("perf.ClassMisses.jdk", entry["benchmark"])
        entry["threads"] = 1
        raw.write_text(json.dumps([entry]))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "misses")

    def test_miss_fixture_is_identical_and_hashed_on_both_revisions(self):
        before, after = self.projects.values()
        original = workload(after, "api")
        for project in self.projects.values():
            install_misses(project)
        expected = workload(before, "misses")
        self.assertNotEqual(original, expected)
        self.assertEqual(expected, workload(after, "misses"))
        for path in ("java/perf/ClassMisses.java", "kotlin/perf/Misses.kt"):
            source = after / "api-benchmarks/src/main" / path
            content = source.read_bytes()
            source.write_bytes(content + b"\n")
            self.assertNotEqual(expected, workload(after, "misses"))
            source.write_bytes(content)

    def test_negative_control_removes_only_the_reflekt_provider(self):
        cp = ["app.jar", "reflekt-runtime-2.jar", "/lib/kotlin-reflect-2.jar"]
        provider = "/lib/reflekt-fallback-2.jar"
        self.assertEqual(os.pathsep.join(cp), without_fallback(os.pathsep.join([*cp, provider])))
        for invalid in (cp, [*cp, provider, provider], [*cp[:2], provider]):
            with self.assertRaisesRegex(ValueError, "provider"):
                without_fallback(os.pathsep.join(invalid))

    def test_miss_pairs_allow_only_the_core_jar_to_change(self):
        def paths(changed):
            return {side: [{"name": jar, "sha256": side if jar == changed else "same"}
                           for jar in ("api-benchmarks.jar", "reflekt-core-2.jar", "reflekt-fallback-2.jar")]
                    for side in self.projects}

        verify_miss_controls(paths("reflekt-core-2.jar"))
        for changed in ("api-benchmarks.jar", "reflekt-fallback-2.jar"):
            with self.assertRaisesRegex(ValueError, "workload"):
                verify_miss_controls(paths(changed))

    def test_cache_pair_rejects_relabelled_receiver_counts_and_threads(self):
        name = "perf.Receivers.invokePair"
        sample = dict(measurement(name), params={"count": "1024"}, threads=4)
        validate_entry(sample, name, PROFILES["smoke"], count=1024, threads=4)
        for count, threads in ((1, 4), (1024, 1)):
            with self.assertRaisesRegex(ValueError, "JMH settings"):
                validate_entry(sample, name, PROFILES["smoke"], count=count, threads=threads)

    def test_cache_pairs_preserve_parameters_in_raw_forks_and_each_table(self):
        engines = ("reflekt", "reflektLite", "full", "lite")
        folders = {key: folder / "cache" for key, folder in self.projects.items()}
        runs = {key: {"revision": key} for key in folders}
        paths = {key: {engine: key + engine for engine in engines} for key in folders}

        def launch(path, benchmark, target, settings, *, count, threads):
            result = [dict(measurement(benchmark), threads=threads, params={"count": str(count)})]
            target.write_text(json.dumps(result))
            return result

        with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh:
            collect(paths, folders, runs, "cache", "smoke", "audit")
        self.assertEqual(2 * 4 * 3 * len(engines), jmh.call_count)
        summarize_pair(self.root, "smoke", runs, "cache")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## 1024 receivers, 16 threads", summary)
        self.assertEqual(12, summary.count("| reflektLite |"))
        raw = folders["after"] / "forks/0/full-invokePair-1024-4.json"
        entry, = json.loads(raw.read_text())
        self.assertEqual("1024", entry["params"]["count"])
        self.assertEqual(4, entry["threads"])
        entry["params"]["count"] = "256"
        raw.write_text(json.dumps([entry]))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "cache")

    def test_repeated_regression_checks_balance_twelve_fresh_fork_pairs_and_reject_truncation(self):
        paths = {side: {engine: engine for engine in API} for side in self.projects}
        runs = {side: {"revision": side} for side in self.projects}

        def launch(cp, benchmark, target, settings):
            self.assertEqual((1, 4, 6, "1s", 21), settings)
            item = dict(measurement(benchmark), warmupIterations=4, measurementIterations=6,
                        warmupTime="1 s", measurementTime="1 s")
            delta = 2 if "after" in target.parts else 0
            item["primaryMetric"]["rawData"] = [[10.0 + delta + int(target.parent.name)] * 6]
            item["secondaryMetrics"]["gc.alloc.rate.norm"]["rawData"] = [[16.0] * 6]
            target.write_text(json.dumps([item]))
            return [item]

        for selection, method in (("lookup", "findAndInvoke"), ("defaults", "invokeDefault")):
            for suite in ("api", "dispatch"):
                plan = schedule(suite, "standard", selection=selection)
                self.assertEqual([], plan["cold"])
                self.assertEqual(12, len(plan["warm"]))
                for engine in API:
                    sides = [first for batch in plan["warm"] for e, op, first in batch if e == engine and op == method]
                    self.assertEqual(["before", "after"] * 6, sides)
                folders = {side: root / suite for side, root in self.projects.items()}
                with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh:
                    collect(paths, folders, runs, suite, "standard", "audit", selection=selection)
                    self.assertEqual(12 * 2 * len(API), jmh.call_count)
                self.assertEqual((12, 4, 6, "1s", 0), runs["after"]["settings"])
            summarize_pair(self.root, "standard", runs, selection)
            text = (self.root / "summary.md").read_text()
            self.assertEqual(2 * len(API), text.count("15.50 | 17.50 | [2.00, 2.00]"))
            raw = self.projects["after"] / "dispatch/forks/11" / f"full-{method}.json"
            raw.unlink()
            with self.assertRaises(FileNotFoundError):
                summarize_pair(self.root, "standard", runs, selection)

    def test_hot_path_pairs_preserve_controls_and_verify_both_workloads(self):
        operations = ("findAndInvoke", "invokeDefault", "read")
        paths = {side: {engine: engine for engine in API} for side in self.projects}
        runs = {side: {"revision": side} for side in self.projects}

        def launch(cp, benchmark, target, settings, **case):
            result = [measurement(benchmark)]
            target.write_text(json.dumps(result))
            return result

        for suite in ("api", "dispatch"):
            plan = schedule(suite, "standard", selection="focus")
            self.assertEqual([], plan["cold"])
            for round_ in plan["warm"]:
                self.assertCountEqual([(e, n) for e, n, _ in round_], [(e, n) for e in API for n in operations])
            folders = {side: root / suite for side, root in self.projects.items()}
            with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh:
                collect(paths, folders, runs, suite, "smoke", "audit", selection="focus")
            self.assertEqual(2 * len(operations) * len(API), jmh.call_count)
        summarize_pair(self.root, "smoke", runs, "focus")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## dispatch · findAndInvoke", summary)
        self.assertIn("## api · read", summary)
        self.assertEqual(6, summary.count("| reflektLite |"))
        raw = self.projects["after"] / "dispatch/forks/0/full-read.json"
        entry, = json.loads(raw.read_text())
        entry["benchmark"] = "perf.ApiCalls.read"
        raw.write_text(json.dumps([entry]))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "focus")

    def test_construction_pairs_cover_lookup_and_cached_calls(self):
        plan = schedule("api", "standard", selection="construction")
        self.assertEqual([], plan["cold"])
        methods = ("construct", "findAndConstruct", "invoke")
        for group in plan["warm"]:
            self.assertCountEqual([(e, n) for e, n, _ in group], [(e, n) for e in API for n in methods])
        with self.assertRaises((KeyError, ValueError)):
            schedule("dispatch", "standard", selection="construction")

        paths = {side: {engine: engine for engine in API} for side in self.projects}
        runs = {side: {"revision": side} for side in self.projects}
        folders = {side: root / "api" for side, root in self.projects.items()}

        def launch(cp, benchmark, target, settings):
            result = [measurement(benchmark)]
            target.write_text(json.dumps(result))
            return result

        with patch("benchmark_runtime_pair.run_jmh", side_effect=launch):
            collect(paths, folders, runs, "api", "smoke", "audit", selection="construction")
        summarize_pair(self.root, "smoke", runs, "construction")
        summary = (self.root / "summary.md").read_text()
        self.assertIn("## api · findAndConstruct", summary)
        self.assertEqual(len(methods), summary.count("| reflektLite |"))
        raw = folders["after"] / "forks/0/full-construct.json"
        raw.write_text(raw.read_text().replace("ApiCalls.construct", "ApiCalls.findAndConstruct"))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(self.root, "smoke", runs, "construction")

    def test_generic_pairs_have_real_controls_and_no_unrelated_cold_path(self):
        plan = schedule("generic", "standard")
        self.assertEqual([], plan["cold"])
        self.assertEqual(3, len(plan["warm"]))
        for index, row in enumerate(plan["warm"]):
            first = ("before", "after")[index % 2]
            self.assertCountEqual(row, [[engine, "generic", first]
                                        for engine in ("full", "lite", "reflekt", "reflektLite")])

    def test_generic_identity_tracks_both_adapters_and_generated_arity(self):
        root = self.projects["before"]
        source = root / "api-benchmarks/src"
        for variant in ["calls", "callsLite", "callsFull"]:
            path = source / variant / "kotlin/perf/Target.kt"
            path.parent.mkdir(parents=True, exist_ok=True)
            original = workload(root, "generic")
            path.write_text("class Target")
            self.assertNotEqual(original, workload(root, "generic"))

    def test_generic_report_uses_original_forks_and_rejects_corrupted_results(self):
        for folder in self.projects.values():
            trial = folder / "generic/forks/0"
            trial.mkdir(parents=True)
            data = [measurement("perf.CallableFeatures.generic")]
            for name in ("full", "lite", "reflekt", "reflektLite"):
                (trial / f"{name}-generic.json").write_text(json.dumps(data))
        root = self.projects["before"].parent
        versions = {key: {"revision": key} for key in self.projects}
        summarize_pair(root, "smoke", versions, "generic")
        self.assertIn("| reflektLite | 10.00 | 10.00 | n/a |", (root / "summary.md").read_text())
        data[0]["threads"] = 4
        (trial / "reflekt-generic.json").write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            summarize_pair(root, "smoke", versions, "generic")

    def test_timing_pairs_keep_correlated_drift_in_one_round(self):
        self.assertEqual((0, 0), margin([100, 200, 300], [105, 210, 315], 1.05, paired=True))
        with self.assertRaisesRegex(ValueError, "paired"):
            margin([10, 20], [10], 1, paired=True)

    def test_jmh_uses_the_expected_operation_iterations_and_batch_size(self):
        name = "perf.ApiCalls.invoke"
        for field in ("measurementIterations", "measurementBatchSize", "forks", "threads"):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "JMH settings"):
                validate_entry({**measurement(name), field: 2}, name, PROFILES["smoke"])
        with self.assertRaisesRegex(ValueError, "JMH settings"):
            validate_entry(measurement(name), "perf.DispatchCalls.invoke", PROFILES["smoke"])
        with self.assertRaisesRegex(ValueError, "samples"):
            validate_entry(measurement(name, float("nan")), name, PROFILES["smoke"])

    def test_small_but_significant_control_shift_cannot_promote_a_regression(self):
        for observed, raw, expected in ((102, "met", "met"), (106, "missed", "incomparable")):
            row = {"verdict": raw}
            assess_controls(row, [100] * 3, [observed] * 3, [("full", [100] * 3, [102] * 3)], paired=True)
            self.assertTrue(row["controls"][0]["drift"])
            self.assertEqual(raw, row["rawVerdict"])
            self.assertEqual(expected, row["verdict"])

    def test_workload_changes_fail_before_preparing_or_timing(self):
        folders = {key: folder / "output" for key, folder in self.projects.items()}
        self.source(self.projects["after"]).write_text("fun invoke() = 2")
        with patch("benchmark_runtime_pair.prepare_api") as compile_api:
            with self.assertRaisesRegex(ValueError, "workload"):
                prepare(self.projects, folders, "api", {})
            compile_api.assert_not_called()
        work = workload(self.projects["before"], "api")
        with self.assertRaisesRegex(ValueError, "Kotlin"):
            dependencies(work, {"jars": {"kotlin-stdlib-2.4.21.jar": 100}}, {})

    def test_smoke_round_trip_uses_both_negative_controls_and_raw_forks(self):
        # Exercise the actual on-disk contract, substituting only the two JVM launches.
        cp = {key: {engine: key + engine for engine in API} for key in self.projects}
        for key, folder in self.projects.items():
            (folder / "scale").mkdir()
            metrics = {"clean": [{"kotlinMs": 1, "wallMs": 2}], "incremental": [{"kotlinMs": 1, "wallMs": 2}],
                       "size": {"providers": 3, "indexCompressedBytes": 1, "directories": 1, "jarBytes": 2,
                                "dependencies": {"reflekt-runtime-1.jar": 1, "kotlin-stdlib-2.5.0.jar": 1}}}
            control = dict(metrics, size=dict(metrics["size"], providers=0, directories=0, indexCompressedBytes=0))
            scale = dict(revision="same", platform="host", java="jdk", published={"core": "same"},
                         warmups=1, daemon=1 if key == "before" else 2, workload=workload(folder, "api"),
                         results={"3": {"full": control, "reflekt": metrics}})
            (folder / "scale/measurements.json").write_text(json.dumps(scale))

        def launch(path, benchmark, target, settings):
            result = [measurement(benchmark)]
            target.write_text(json.dumps(result))
            return result

        for suite in ("api", "dispatch"):
            folders = {key: folder / suite for key, folder in self.projects.items()}
            for folder in folders.values():
                folder.mkdir()
            runs = {key: dict(revision="same", platform="host", java="jdk", published={"core": "same"},
                              artifacts={engine: {"jars": {"kotlin-stdlib-2.5.0.jar": 1}} for engine in API},
                              workload=workload(self.projects[key], suite), suite=suite, profile="smoke",
                              settings=PROFILES["smoke"]) for key in self.projects}
            with patch("benchmark_runtime_pair.run_jmh", side_effect=launch) as jmh, \
                    patch("benchmark_runtime_pair.first_use", return_value={"firstUseMs": 5, "wallMs": 12}) as start:
                collect(cp, folders, runs, suite, "smoke", "audit")
            self.assertEqual(2 * len(API), start.call_count)
            self.assertEqual(2 * len(API) * len(OPERATIONS[suite]), jmh.call_count)
            for i in range(0, jmh.call_count, 2):
                first, second = [call.args for call in jmh.call_args_list[i:i + 2]]
                self.assertEqual(first[1], second[1])
                self.assertNotEqual(first[0], second[0])

        runs = [read_run(folder, "same", "smoke") for folder in self.projects.values()]
        rows = report(*runs, "smoke")
        self.assertTrue(all(row["verdict"] == "preview" for row in rows))
        row = next(r for r in rows if r["metric"] == "dispatch · reflektLite invoke" and r["unit"] == "ns/op")
        self.assertEqual(["dispatch · lite invoke", "dispatch · reflektLite direct"],
                         [control["metric"] for control in row["controls"]])
        after = self.projects["after"] / "api/measurements.json"
        data = json.loads(after.read_text())
        dispatch = self.projects["after"] / "dispatch/measurements.json"
        old = dispatch.read_text()
        dispatch.write_text(json.dumps(dict(json.loads(old), classpathProtocol=1)))
        with self.assertRaisesRegex(ValueError, "Mixed runtime classpath"):
            read_run(self.projects["after"], "same", "smoke")
        dispatch.write_text(old)
        with self.assertRaisesRegex(ValueError, "protocol"):
            report(runs[0], dict(runs[1], startupProtocol=1), "smoke")
        after.write_text(json.dumps(dict(data, startupProtocol=99)))
        with self.assertRaisesRegex(ValueError, "protocol"):
            read_run(self.projects["after"], "same", "smoke")
        changed = list(data["settings"])
        changed[-1] += 1
        after.write_text(json.dumps(dict(data, settings=changed)))
        with self.assertRaisesRegex(ValueError, "profiles"):
            read_run(self.projects["after"], "same", "smoke")
        samples = data["cold"]["full"]
        data["cold"]["full"] = []
        after.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            read_run(self.projects["after"], "same", "smoke")
        data["cold"]["full"] = samples
        data["schedule"]["warm"][0].pop()
        after.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "schedule"):
            read_run(self.projects["after"], "same", "smoke")
        raw = self.projects["before"] / "api/forks/0/full-read.json"
        changed = json.loads(raw.read_text())
        changed[0]["primaryMetric"]["rawData"][0][0] = 99
        raw.write_text(json.dumps(changed))
        with self.assertRaisesRegex(ValueError, "raw forks"):
            read_run(self.projects["before"], "same", "smoke")
