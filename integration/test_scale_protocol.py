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
from benchmark_inputs import MODULES
from export_benchmarks import snapshot


def jars(engine, info, *, legacy=False):
    names = ["kotlin-stdlib-2.5.0.jar"]
    if engine.startswith("reflekt"):
        names += ["runtime-2.jar"] if legacy else ["reflekt-core-2.jar", "reflekt-runtime-2.jar"]
    if engine in ("full", "reflektFull"):
        names.append("kotlin-reflect-2.5.0.jar")
    if engine in ("lite", "reflektLite"):
        names.append("kotlinx.reflect.lite-1.jar")
    if not legacy and engine == "reflektLite":
        names.append("reflekt-lite-2.jar")
    if not legacy and engine == "reflektFull":
        names.append("reflekt-fallback-2.jar")
    return [dict(name=name, **info) for name in names]

class ScaleProtocolTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        (self.root / "cpu.txt").write_text("Model name: local")
        self.enterContext(redirect_stdout(io.StringIO()))
        self.enterContext(patch.object(scale, "OUTPUT", self.root))
        self.info = dict(bytes=1024, sha256="d" * 64)
        self.enterContext(patch.object(scale, "inputs", return_value=dict(
            revision="r", published={"reflekt-" + name: self.info for name in MODULES},
            classpathProtocol=1, dirty=False,
        )))
        self.enterContext(patch.object(scale, "verify_inputs"))
        self.enterContext(patch.object(scale.subprocess, "check_output", return_value="JDK"))
        self.enterContext(patch.object(scale, "consumer", self.consumer))
        self.enterContext(patch.object(scale, "build", self.build))
        self.enterContext(patch.object(scale, "footprint", side_effect=lambda cp, engine, count: {
            "jarBytes": 1024, "providers": 1 if engine == "reflektNarrow" else count if engine.startswith("reflekt") else 0,
            "directories": int(engine.startswith("reflekt")), "indexCompressedBytes": 50 if engine.startswith("reflekt") else 0,
            "dependencies": {jar["name"]: jar["bytes"] for jar in jars(engine, self.info)},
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
            selection = Path(log[1].replace("%p", str(pid)))
            selection.touch()
            if self.failure == "cache":
                selection.write_text("[warning][codecache] CodeCache is full. Compiler has been disabled.\n")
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
        row["runtimeJars"] = jars(engine, self.info)
        app = dict(name="scale.jar", bytes=1024, sha256=("c" if clean else "e") * 64)
        return (engine,), dict(kotlinMs=1, wallMs=7, application=app,
                              gradle=dict(daemon=pid, engine=engine, tasks=tasks))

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
        for failure in ("reuse", "restart", "selection", "cache"):
            self.events.clear()
            self.failure = failure
            with self.subTest(failure=failure), self.assertRaises(ValueError):
                self.collect("--classes", "1", "3", "--engines", "reflekt", "--repeats", "1", "--cold", "1")

    def test_replay_checks_checkout_and_measuring_host_before_rendering_scale(self):
        head = "b" * 40
        record = dict(self.collect(), revision=head, platform="Linux x86_64", java='openjdk version "17.0.21"')
        path = self.root / "measurements.json"
        path.write_text(json.dumps(record))
        (self.root / "summary.md").write_text(scale.summary(record))
        self.assertEqual(record, scale.replay(self.root, head))
        with self.assertRaises(ValueError):
            scale.replay(self.root, "a" * 40)
        with self.assertRaises(ValueError):
            scale.replay(self.root, head, large=True)
        for change in (dict(java='openjdk version "25.0.1"'), dict(platform=""), dict(dirty=True)):
            with self.subTest(change=change), self.assertRaises(ValueError):
                path.write_text(json.dumps(record | change))
                scale.replay(self.root, head)
        path.write_text(json.dumps(record))
        (self.root / "cpu.txt").write_text("Model name:  ")
        with self.assertRaises(ValueError):
            scale.replay(self.root, head)

    def test_export_replays_jars_after_the_edit_and_during_warmup(self):
        data = self.collect()
        scale.validate_standard(data, self.root)
        for change in ("missing", "foreign", "clean", "warmup", "no edit", "size", "index", "directories", "summary"):
            with self.subTest(change=change), self.assertRaises(ValueError):
                raw = copy.deepcopy(data)
                row = raw["results"]["100"]["reflekt"]
                if change == "missing":
                    row["runtimeJars"].pop()
                elif change == "foreign":
                    row["runtimeJars"][-1]["sha256"] = "0" * 64
                elif change == "clean":
                    del row["clean"][-1]["application"]
                elif change == "warmup":
                    row["warmup"]["incremental"][1]["application"]["sha256"] = "b" * 64
                elif change == "no edit":
                    for part in (row, row["warmup"]):
                        for trial in part["incremental"]:
                            trial["application"] = row["clean"][0]["application"]
                elif change == "size":
                    row["size"]["jarBytes"] += 1
                elif change == "index":
                    row["size"]["indexCompressedBytes"] = 1024
                elif change == "directories":
                    row["size"]["directories"] = 0
                elif change == "summary":
                    (self.root / "summary.md").write_text("stale")
                scale.validate_standard(raw, self.root)

    def test_large_profile_is_distinct_and_checks_the_same_daemon_contract(self):
        with patch.object(scale, "write_model", lambda *_: None):
            data = self.collect("--classes", "1000", "10000", "--engines", "full", "reflekt", "reflektNarrow",
                                "--heap-mib", "8192")
        scale.validate_standard(data, self.root, large=True)
        with self.assertRaises(ValueError):
            scale.validate_standard(data, self.root)
        for change in ("classes", "daemon", "heap", "providers"):
            with self.subTest(change=change), self.assertRaises(ValueError):
                raw = copy.deepcopy(data)
                row = raw["results"]["10000"]["reflektNarrow"]
                if change == "classes":
                    raw["classes"] = [1, 100, 500]
                elif change == "daemon":
                    row["incremental"][-1]["daemon"] += 1
                elif change == "heap":
                    raw["heapMiB"] = 4096
                else:
                    row["size"]["providers"] = 10000
                scale.validate_standard(raw, self.root, large=True)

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
        log = next(self.root.rglob("codecache-*.txt"))
        log.write_text("[warning][codecache] CodeCache is full. Compiler has been disabled.\n")
        with self.assertRaisesRegex(ValueError, "CodeCache"):
            export(data)
        log.unlink()
        with self.assertRaises(ValueError):
            export(data)
