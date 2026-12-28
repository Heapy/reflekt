"""Scale collection and publication must prove independent warm-up for each class count."""
from contextlib import contextmanager, redirect_stdout
import copy
import io
import json
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import patch

import benchmark_scale as scale
from export_benchmarks import snapshot


class ScaleProtocolTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        (self.root / "cpu.txt").write_text("Model name: local")
        self.enterContext(redirect_stdout(io.StringIO()))
        self.enterContext(patch.object(scale, "OUTPUT", self.root))
        self.enterContext(patch.object(scale, "inputs", return_value=dict(revision="r", published={}, dirty=False)))
        self.enterContext(patch.object(scale, "verify_inputs"))
        self.enterContext(patch.object(scale.subprocess, "check_output", return_value="JDK"))
        self.enterContext(patch.object(scale, "consumer", self.consumer))
        self.enterContext(patch.object(scale, "build", self.build))
        self.enterContext(patch.object(scale, "footprint", side_effect=lambda cp, engine, count: {
            "jarBytes": 1024, "providers": 1 if engine == "reflektNarrow" else count if engine.startswith("reflekt") else 0,
        }))
        self.enterContext(patch.object(scale, "cold", side_effect=lambda cases, n: {
            engine: [dict(firstUseMs=1, wallMs=12) for _ in range(n)] for engine in cases
        }))
        self.hosts, self.events = [], []
        self.failure = ""

    @contextmanager
    def consumer(self, prefix):
        with tempfile.TemporaryDirectory(dir=self.root) as work:
            folder = Path(work)
            (folder / "scale/src/main/kotlin").mkdir(parents=True)
            (folder / "gradle.properties").touch()
            (folder / "settings.gradle.kts").touch()
            self.hosts.append(folder)
            yield folder

    def build(self, project, engine, clean, heap, row, published):
        config = (project / "gradle.properties").read_text()
        log = re.search(r'codecache=warning:file=([^"]+)', config)
        pid = 123 if self.failure == "reuse" or not log else 123 + len(self.hosts)
        if self.failure == "restart" and len(self.events) == 1:
            pid += 1
        if log and self.failure != "selection":
            Path(log[1].replace("%p", str(pid))).touch()
        (project / "gradle.pid").write_text(str(pid))
        self.events.append((pid, engine, clean))
        start = 10 * len(self.events)
        tasks = {":scale:compileKotlin": [start, start + 1, "executed"],
                 ":scale:jar": [start + 2, start + 3, "executed"],
                 ":scale:scaleClasspath": [start + 3, start + 4, "executed"]}
        if clean:
            tasks[":scale:clean"] = [start - 1, start, "executed"]
        if engine.startswith("reflekt"):
            tasks[":scale:indexReflekt"] = [start + 1, start + 2, "executed" if clean else "up-to-date"]
        return (engine,), dict(kotlinMs=1, wallMs=7, gradle=dict(daemon=pid, engine=engine, tasks=tasks))

    def collect(self, *args):
        with patch.object(sys, "argv", ["benchmark_scale.py", *args]):
            scale.main()
        return json.loads((self.root / "measurements.json").read_text())

    def test_sizes_in_both_orders_get_distinct_daemons_and_five_excluded_pairs(self):
        for sizes in (("100", "500"), ("500", "100")):
            self.events.clear()
            data = self.collect("--classes", *sizes, "--engines", "full", "reflekt",
                                "--repeats", "2", "--cold", "1", "--heap-mib", "8192")
            self.assertEqual(2 * 2 * 2 * (2 + 5), len(self.events))
            self.assertEqual(2, len({pid for pid, _, _ in self.events}))
            self.assertEqual(set(sizes), set(data["results"]))
            for values in data["results"].values():
                for engine in values.values():
                    for phase in ("clean", "incremental"):
                        self.assertEqual(5, len(engine["warmup"][phase]))
                        self.assertEqual(2, len(engine[phase]))
            self.assertIn("5 excluded", (self.root / "summary.md").read_text())

    def test_collection_rejects_reuse_restart_and_missing_selection_evidence(self):
        for failure in ("reuse", "restart", "selection"):
            self.events.clear()
            self.failure = failure
            with self.subTest(failure=failure), self.assertRaises(ValueError):
                self.collect("--classes", "1", "3", "--engines", "reflekt", "--repeats", "1", "--cold", "1")

    def test_standard_export_replays_warmups_and_execution_order(self):
        data = self.collect()
        def export(raw):
            (self.root / "measurements.json").write_text(json.dumps(raw))
            return snapshot(self.root, "scale", {"revision": "r"})

        self.assertEqual(1, export(data)["scaleProtocol"])
        for failure in ("removed", "downgrade", "partial", "swapped", "pid", "restart", "classes", "warmups",
                        "sample", "bad pid", "missing pid", "engine", "heap", "providers", "missing cold"):
            raw = copy.deepcopy(data)
            row = raw["results"]["100"]["full"]
            if failure == "removed":
                del raw["scaleProtocol"]
            elif failure == "downgrade":
                raw["scaleProtocol"] = False
            elif failure == "partial":
                row["warmup"]["clean"].pop()
            elif failure == "swapped":
                row["clean"][0], row["warmup"]["clean"][0] = row["warmup"]["clean"][0], row["clean"][0]
            elif failure == "pid":
                other = raw["results"]["500"]["full"]["clean"][0]["daemon"]
                for engine in raw["results"]["100"].values():
                    for part in (engine["warmup"], engine):
                        for phase in ("clean", "incremental"):
                            for sample in part[phase]:
                                sample["daemon"] = sample["gradle"]["daemon"] = other
            elif failure == "restart":
                row["warmup"]["clean"][0]["daemon"] += 1
            elif failure == "classes":
                raw["results"]["3"] = raw["results"]["1"]
            elif failure == "warmups":
                raw["warmups"] = 1
            elif failure == "sample":
                row["incremental"][0] = row["incremental"][1]
            elif failure == "bad pid":
                row["incremental"][-1]["daemon"] = float(row["incremental"][-1]["daemon"])
            elif failure == "missing pid":
                del row["clean"][-1]["daemon"]
            elif failure == "engine":
                raw["engines"][0] = 4
            elif failure == "heap":
                raw["heapMiB"] = 8192
            elif failure == "providers":
                raw["results"]["100"]["reflekt"]["size"]["providers"] = 500
            elif failure == "missing cold":
                del row["cold"]
            with self.subTest(failure=failure), self.assertRaises(ValueError):
                export(raw)
        next(self.root.rglob("codecache-*.txt")).unlink()
        with self.assertRaises(ValueError):
            export(data)
