import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import benchmark
from export_benchmarks import OPERATIONS, snapshot


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        (self.root / "cpu.txt").write_text("Model name: local")
        self.runs = []

    def launch(self, path, method, file, settings):
        self.assertEqual(settings[0], 1)
        self.assertEqual(settings[1:], benchmark.PROFILES["standard"][1:])
        self.runs.append([path, method])
        value = (10, 11, 12)[int(file.parent.name)]
        row = dict(benchmark=method, mode="avgt", forks=1, threads=1, jvmArgs=benchmark.JAVA[1:], jmhVersion="1.37",
                   warmupIterations=4, measurementIterations=6, warmupBatchSize=1, measurementBatchSize=1,
                   warmupTime="1 s", measurementTime="1 s",
                   primaryMetric={"rawData": [[value] * 6], "scoreUnit": "ns/op"},
                   secondaryMetrics={"gc.alloc.rate.norm": {"rawData": [[2] * 6], "scoreUnit": "B/op"}})
        file.write_text(json.dumps([row]))
        return [row]

    def collect(self, suite):
        names = benchmark.API + (["handles"] if suite == "all" else [])
        paths = {name: name for name in names}
        with patch.object(benchmark, "REPORT", self.root), patch.object(benchmark, "run_jmh", self.launch):
            plan, warm = benchmark.interleaved(paths, suite, "standard")
        self.assertEqual(self.runs, sum(plan, []))
        self.assertEqual(plan, benchmark.fork_order(suite, "standard"))
        return plan, warm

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
        plan, warm = self.collect("dispatch")
        report = dict(settings=benchmark.PROFILES["standard"], revision="rev", platform="local", java="jdk",
                      profile="standard", suite="dispatch", warm=warm, artifacts={}, forkOrder=plan,
                      cold={engine: [{"firstUseMs": 1.0, "wallMs": 2.0}] * 21 for engine in warm})
        def export(data):
            (self.root / "measurements.json").write_text(json.dumps(data))
            return snapshot(self.root, "dispatch", {"revision": "rev"})

        data = export(report)["warm"]["full"]["read"]
        self.assertEqual(data["ns"], 11)
        self.assertEqual(data["bytes"], 2)
        self.assertIsNone(data["error"])
        self.assertAlmostEqual(data["forkCI95"], 2.48413771, places=6)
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
