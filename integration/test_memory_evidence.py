"""Replay compiler process evidence after moving an artifact to a different machine."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_memory import memory
from memory_evidence import read_task, task_digest
from test_compiler_memory import API, CLEAN, SAMPLE


class TaskEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name) / "0/after/indexed/clean"
        self.probe = self.folder / "probe"
        self.probe.mkdir(parents=True)
        self.samples = [1024, 9216, 3072]
        self.rss = self.folder / "rss-bytes.json"
        self.rss.write_text(json.dumps(self.samples))
        self.info = dict(kotlin="2.5.0", heapMiB=2048, jvm=dict(java="17.0.21+5", heapMaxBytes=2147483648))
        before = dict(pid=8, started=2, heapUsedBytes=100, nonHeapUsedBytes=30, gcCount=2, gcTimeMs=4)
        after = dict(before, gcCount=3)
        retained = dict(after, gcCount=4, heapUsedBytes=83)
        before["jvm"] = self.info["jvm"]
        for name, value in (("before", before), ("after", after), ("retained", retained)):
            (self.probe / (name + ".json")).write_text(json.dumps(value))
            if name != "retained":
                (self.probe / (name + ".ack")).touch()
        self.gc = b"GC(10) Pause Full (System.gc()) 220M->110M(401M) 30.0ms\n"
        self.log = self.folder.parent / "gc-8.log"
        self.log.write_bytes(b"start\n" + self.gc + b"continued\n")
        self.report = self.folder / "kotlin.txt"
        self.report.write_text("""Gradle start parameters:
  tasks = [:scale:clean, :scale:scaleClasspath]
  current dir = /work/after/build/memory-temp
  project properties args = [kotlin.compiler.execution.strategy: in-process, kotlin.incremental: true, kotlin.daemon.useFallbackStrategy: false, compiler: 2.5.0, scaleEngine: reflekt]
  system properties args = [org.gradle.jvmargs: -Xmx2048m -Dfile.encoding=UTF-8 -XX:ReservedCodeCacheSize=512m -XX:-DisableExplicitGC -XX:-ExplicitGCInvokesConcurrent "-Xlog:gc=info:file=/work/results/2.5.0/0/after/indexed/gc-%p.log"]
""" + CLEAN)
        (self.folder / "gradle.log").write_text("> Task :scale:compileKotlin\nBUILD SUCCESSFUL in 1s\n")
        self.row = memory(before, after, retained, self.samples, self.gc.decode())
        self.row.update(files=sorted([API, SAMPLE]), reason="Unknown inputs changes",
                        gcRange=[6, 6 + len(self.gc)], rawSha256=task_digest(self.folder, self.gc))

    def check(self):
        return read_task(self.folder, self.row, self.info, "reflekt", [API, SAMPLE])

    def test_move_artifact_and_check_nonpeak_samples_and_probes(self):
        self.check()
        for file, value in ((self.rss, "[1025, 9216, 3072]"), (self.probe / "before.ack", "stale"),
                            (self.probe / "retained.json", "{}"), (self.log, "GC(10) Pause Young\n")):
            saved = file.read_bytes()
            file.write_text(value)
            with self.subTest(file=file), self.assertRaises(ValueError):
                self.check()
            file.write_bytes(saved)

    def test_recompute_measurements_even_when_digest_matches(self):
        for key, wrong in (("peakRssBytes", 8192), ("sampleCount", 3.0), ("files", [SAMPLE]),
                           ("gcRange", [0, 5]), ("after", {**self.row["after"], "pid": 7})):
            original = self.row[key]
            self.row[key] = wrong
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.check()
            self.row[key] = original

    def test_recompute_task_identity_instead_of_trusting_log_checksums(self):
        text = self.report.read_text()
        for before, after in ((":scale:clean, ", ""), ("2.5.0", "2.4.21"), ("scaleEngine: reflekt", "scaleEngine: full"),
                              ("0/after/", "0/before/"), ("-Xmx2048m", "-Xmx4096m"), (API, "Lost.kt"),
                              ("useFallbackStrategy: false", "useFallbackStrategy: true")):
            self.report.write_text(text.replace(before, after))
            self.row["rawSha256"] = task_digest(self.folder, self.gc)
            with self.subTest(key=before), self.assertRaises(ValueError):
                self.check()
