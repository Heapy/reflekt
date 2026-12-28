import copy
from contextlib import ExitStack
from itertools import count
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import benchmark
from benchmark_inputs import CLASSPATH_PROTOCOL, MODULES, fingerprint, resolved_jars
from comparison_evidence import replay
from export_benchmarks import OPERATIONS, snapshot


AFTER = "d" * 40


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "report"
        self.root.mkdir()
        self.jars = Path(temp.name) / "inputs"
        self.jars.mkdir()
        (self.root / "cpu.txt").write_text("Model name: local")
        self.runs = []
        self.engines = {}

    def jar(self, name):
        jar = self.jars / (name + ".jar")
        jar.write_text(name)
        return jar

    def classpath(self, engine):
        names = ["kotlin-stdlib-2.5.0", "jmh-core-1.37"]
        if engine in ("lite", "reflektLite", "handles"):
            names += ["kotlinx.reflect.lite-1.2.0-RC", "kotlin-metadata-jvm-2.5.0"]
        if engine in ("full", "reflektFull", "handles"):
            names.append("kotlin-reflect-2.5.0")
        if engine.startswith("reflekt") or engine == "handles":
            names += ["reflekt-runtime-2.0", "reflekt-core-2.0"]
        if engine in ("reflektFull", "handles"):
            names.append("reflekt-fallback-2.0")
        if engine in ("reflektLite", "handles"):
            names.append("reflekt-lite-2.0")
        if engine == "handles":
            names.append("reflekt-dsl-2.0")
        else:
            names.insert(0, "api-benchmarks")
        cp = ":".join(str(self.jar(name)) for name in names)
        self.engines[cp] = engine
        return cp

    def prepare(self, project, engine, dispatch, published):
        cp = self.classpath(engine)
        jars = resolved_jars(cp)
        source = "Route" if dispatch else "Workload"
        code = {"full": "getKotlinClass:", "lite": "getLiteKClass:",
                "reflektLite": "LiteKt.liteClass: liteSingleMember:"}.get(
                    engine, "indexedCallable: indexedSingleMember: indexedMemberTarget: indexedClassFlag: "
                            "indexedSingleConstructor: indexedConstructorTarget:")
        (self.root / f"{engine}.bytecode.txt").write_text(f"class perf.ApiKt {{}} class perf.{source} {{ {code} }}")
        return cp, dict(classpath=jars, jars={e["name"]: e["bytes"] for e in jars},
                        indexCompressedBytes=int(engine.startswith("reflekt")))

    def handles(self, project, published):
        cp = self.classpath("handles")
        return cp, dict(runtimeJars=resolved_jars(cp, application=None), cleanSeconds=1.0,
                        incrementalSeconds=0.5, jarBytes=256)

    @staticmethod
    def output(args, **kwargs):
        if args[:2] == ["java", "-version"]:
            return 'openjdk version "17.0.1"\nOpenJDK 64-Bit Server VM (build 17.0.1+2, mixed mode)'
        if args[0] == "javap":
            return "class perf.Construct { " + " ".join(
                f"perf.Target {op}()" for op in OPERATIONS["handles"]) + " } class perf.Cold { }"
        return "10000000\n"

    def capture(self, suite):
        published = {"reflekt-" + name: fingerprint(self.jar(f"reflekt-{name}-2.0")) for name in MODULES}
        info = dict(revision=AFTER, dirty=False, published=published, classpathProtocol=CLASSPATH_PROTOCOL)
        with ExitStack() as stack:
            for name, value in {
                "inputs": lambda: info, "REPORT": self.root, "verify_inputs": lambda _: None,
                "prepare_api": self.prepare, "prepare_handles": self.handles, "endpoints": lambda _: None,
                "run_jmh": self.launch,
            }.items():
                stack.enter_context(patch.object(benchmark, name, value))
            stack.enter_context(patch.object(benchmark.subprocess, "check_output", side_effect=self.output))
            stack.enter_context(patch.object(benchmark.time, "perf_counter_ns", side_effect=count(10_000_000, 20_000_000)))
            stack.enter_context(patch("builtins.print"))
            benchmark.measure(self.jars, SimpleNamespace(profile="standard", suite=suite))
        report = json.loads((self.root / "measurements.json").read_text())
        self.assertEqual(self.runs, sum(report["forkOrder"], []))
        return report

    def launch(self, path, method, file, settings):
        self.assertEqual(settings[0], 1)
        self.assertEqual(settings[1:], benchmark.PROFILES["standard"][1:])
        self.runs.append([self.engines[path], method])
        value = (10, 11, 12)[int(file.parent.name)]
        row = dict(benchmark=method, mode="avgt", forks=1, threads=1, jvmArgs=benchmark.JAVA[1:], jmhVersion="1.37",
                   jvm="/jdk/bin/java", jdkVersion="17.0.1", vmName="OpenJDK 64-Bit Server VM", vmVersion="17.0.1+2",
                   warmupIterations=4, measurementIterations=6, warmupBatchSize=1, measurementBatchSize=1,
                   warmupTime="1 s", measurementTime="1 s",
                   primaryMetric={"score": value, "rawData": [[value] * 6], "scoreUnit": "ns/op"},
                   secondaryMetrics={"gc.alloc.rate.norm": {"score": 2, "rawData": [[2] * 6], "scoreUnit": "B/op"}})
        file.write_text(json.dumps([row]))
        return [row]

    def test_rounds_never_separate_engines_of_one_operation(self):
        for suite in ("api", "dispatch", "all", "handles"):
            plan = benchmark.fork_order(suite, "standard")
            self.assertEqual(len(plan), 3)
            self.assertNotEqual(plan[0], plan[1])
            for group in plan:
                groups = [case for case in group if case[0] != "handles"]
                handles = [name.split(".")[-1] for engine, name in group if engine == "handles"]
                self.assertCountEqual(handles, OPERATIONS["handles"] if suite in ("handles", "all") else [])
                ops = "dispatch" if suite == "dispatch" else "api"
                self.assertCountEqual([tuple(case) for case in groups],
                    [(engine, benchmark.CLASSES[ops] + "." + name) for name in OPERATIONS[ops]
                     for engine in benchmark.API] if suite != "handles" else [])
                for i in range(0, len(groups), len(benchmark.API)):
                    window = groups[i:i + len(benchmark.API)]
                    self.assertEqual(len({case[1] for case in window}), 1)

    def test_rebuilds_public_data_from_raw_forks(self):
        report = self.capture("dispatch")

        def export(data):
            (self.root / "measurements.json").write_text(json.dumps(data))
            return snapshot(self.root, "dispatch", {"revision": AFTER})

        data = export(report)["warm"]["full"]["read"]
        self.assertEqual(data["ns"], 11)
        self.assertEqual(data["bytes"], 2)
        self.assertIsNone(data["error"])
        self.assertAlmostEqual(data["forkCI95"], 2.48413771, places=6)
        self.assertEqual([[n] * 6 for n in (10, 11, 12)], data["samples"])
        for key, invalid in (("firstUseMs", True), ("wallMs", False), ("wallMs", 0.5), ("firstUseMs", 0)):
            broken = copy.deepcopy(report)
            broken["cold"]["full"][-1][key] = invalid
            with self.subTest(field=key, value=invalid), self.assertRaisesRegex(ValueError, "fresh JVM"):
                export(broken)
        for key in ("bytes", "ns"):
            broken = copy.deepcopy(report)
            broken["warm"]["full"]["read"][key] += 5
            with self.assertRaises(ValueError):
                export(broken)
        broken = copy.deepcopy(report)
        broken["forkOrder"][0].reverse()
        with self.assertRaises(ValueError):
            export(broken)
        raw = self.root / "forks/0/full-read.json"
        sample = json.loads(raw.read_text())
        for key in ("jvmArgs", "benchmark"):
            broken = copy.deepcopy(sample)
            broken[0][key] = "changed"
            raw.write_text(json.dumps(broken))
            with self.assertRaises(ValueError):
                export(report)
        sample[0]["primaryMetric"]["rawData"][0][0] += 1
        raw.write_text(json.dumps(sample))
        with self.assertRaises(ValueError):
            export(report)

    def test_all_replays_offline_including_handles_and_original_cold_samples(self):
        report = self.capture("all")
        with patch("subprocess.Popen", side_effect=AssertionError("unexpected process")):
            self.assertEqual(report, replay(self.root, AFTER, "all"))
        for revision, suite, legacy in ((AFTER, "dispatch", False), ("a" * 40, "all", False), (AFTER, "all", True)):
            with self.assertRaises(ValueError):
                replay(self.root, revision, suite, legacy=legacy)
        # One outlier leaves the rounded medians in summary.md unchanged.
        report["cold"]["handles.typed"][0]["firstUseMs"] += 1
        (self.root / "measurements.json").write_text(json.dumps(report))
        with self.assertRaises(ValueError):
            replay(self.root, AFTER, "all")

    def test_changed_observation_receipt_cannot_hide_reordered_or_invalid_fresh_processes(self):
        report = self.capture("dispatch")
        path = self.root / "observations.json"
        original = path.read_text()
        for field, value in (("case", "unknown"), ("main", ["perf.Cold"]), ("stdout", "1000\n"),
                             ("startNs", False), ("startNs", 1), ("endNs", -1)):
            data = json.loads(original)
            data["cold"][1][field] = value
            path.write_text(json.dumps(data))
            report["observations"] = fingerprint(path)
            (self.root / "measurements.json").write_text(json.dumps(report))
            with self.subTest(field=field), self.assertRaises(ValueError):
                replay(self.root, AFTER, "dispatch")
        path.unlink()
        with self.assertRaises(ValueError):
            replay(self.root, AFTER, "dispatch")

    def test_legacy_replay_requires_original_forks_and_each_reported_score(self):
        report = self.capture("all")
        del report["observations"]
        (self.root / "observations.json").unlink()
        (self.root / "handles.bytecode.txt").unlink()
        (self.root / "measurements.json").write_text(json.dumps(report))
        with self.assertRaises(ValueError):
            replay(self.root, AFTER, "all")
        self.assertEqual(report, replay(self.root, AFTER, "all", legacy=True))
        target = self.root / "forks/0/handles-direct.json"
        original = target.read_text()
        for key in ("primaryMetric", "gc.alloc.rate.norm", "params", "jdkVersion", "vmName", "jvmArgs"):
            raw = json.loads(original)
            if key in ("primaryMetric", "gc.alloc.rate.norm"):
                metric = raw[0].get(key) or raw[0]["secondaryMetrics"][key]
                metric["score"] += 1
            else:
                raw[0][key] = {"count": "1"} if key == "params" else "unexpected"
            target.write_text(json.dumps(raw))
            with self.subTest(key=key), self.assertRaises(ValueError):
                replay(self.root, AFTER, "all", legacy=True)
        target.unlink()
        with self.assertRaises(ValueError):
            replay(self.root, AFTER, "all", legacy=True)

    def test_wrong_jvm_bytecode_classpath_and_summary_are_rejected(self):
        report = self.capture("dispatch")
        artifact = report["artifacts"]["full"]
        for item, key, wrong in (
            (report, "dirty", 0), (report, "profile", "quick"), (report, "java", 'openjdk version "21"'),
            (report, "classpathProtocol", True), (report, "settings", [3, 4, 6, "1s", 20]),
            (artifact["classpath"][1], "sha256", "0" * 64), (artifact, "indexCompressedBytes", 1),
            (artifact, "classpath", artifact["classpath"][::-1]), (report["warm"]["full"]["read"], "forkCI95", 0),
        ):
            with self.subTest(key=key):
                old = item[key]
                item[key] = wrong
                (self.root / "measurements.json").write_text(json.dumps(report))
                with self.assertRaises(ValueError):
                    replay(self.root, AFTER, "dispatch")
                item[key] = old
        (self.root / "measurements.json").write_text(json.dumps(report))
        for file in ("summary.md", "cpu.txt", "lite.bytecode.txt", "forks/0/reflekt-read.json", "observations.json"):
            path = self.root / file
            saved = path.read_bytes()
            path.write_bytes(saved + b"\n")
            with self.subTest(file=file), self.assertRaises(ValueError):
                replay(self.root, AFTER, "dispatch")
            path.write_bytes(saved)
        (self.root / "forks/0/unexpected.json").write_text("[]")
        with self.assertRaises(ValueError):
            replay(self.root, AFTER, "dispatch")

    def test_scale_export_checks_fresh_jvm_and_compilation_times(self):
        def samples():
            return dict(clean=[dict(wallMs=3, kotlinMs=2) for _ in range(5)],
                        incremental=[dict(wallMs=3, kotlinMs=2) for _ in range(5)],
                        cold=[dict(firstUseMs=1, wallMs=1) for _ in range(11)])

        results = {n: {engine: samples() for engine in benchmark.API + ["reflektNarrow"]} for n in ("1", "100", "500")}

        def export():
            report = dict(revision="r", platform="local", java="jdk", results=results)
            (self.root / "measurements.json").write_text(json.dumps(report))
            return snapshot(self.root, "scale", {"revision": "r"})

        self.assertEqual(export()["results"], results)
        row = results["500"]["reflektNarrow"]
        for phase in ("clean", "incremental"):
            for field, value in (("kotlinMs", True), ("kotlinMs", 0), ("wallMs", -1), ("wallMs", 1)):
                row[phase][3][field] = value
                with self.subTest(phase=phase, field=field, value=value), self.assertRaisesRegex(ValueError, "compilation"):
                    export()
                row[phase] = samples()[phase]
        del row["cold"][8]["wallMs"]
        with self.assertRaisesRegex(ValueError, "fresh JVM"):
            export()
