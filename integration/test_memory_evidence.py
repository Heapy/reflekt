"""Replay compiler process evidence after moving an artifact to a different machine."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import compiler_rss
from compiler_memory import memory
from memory_evidence import read_task, task_digest
from test_compiler_daemon import daemon_report
from test_compiler_memory import API, CLEAN, SAMPLE, timeline


class TaskEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name) / "0/after/indexed/clean"
        self.probe = self.folder / "probe"
        self.probe.mkdir(parents=True)
        self.samples = timeline(8, [1024, 9216, 3072])
        self.rss = self.folder / "rss-bytes.json"
        self.rss.write_text(json.dumps(self.samples))
        self.info = dict(kotlin="2.5.0", heapMiB=2048, jvm=dict(java="17.0.21+5", heapMaxBytes=2147483648),
                         system="Linux", rssProtocol=compiler_rss.PROTOCOL, rssSource=compiler_rss.SOURCE["Linux"])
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
        self.row = memory(before, after, retained, self.samples, self.gc.decode(), system="Linux")
        self.row.update(files=sorted([API, SAMPLE]), reason="Unknown inputs changes",
                        gcRange=[6, 6 + len(self.gc)], rawSha256=task_digest(self.folder, self.gc))

    def check(self, *, legacy=False):
        return read_task(self.folder, self.row, self.info, "reflekt", [API, SAMPLE], legacy=legacy)

    def test_recomputed_digest_does_not_make_two_boundary_readings_a_valid_peak(self):
        self.rss.write_text("[1024, 3072]")
        self.row.update(peakRssBytes=3072, sampleCount=2, rawSha256=task_digest(self.folder, self.gc))
        with self.assertRaisesRegex(ValueError, "RSS"):
            self.check()

    def test_timing_is_replayed_after_a_fresh_digest_and_never_relaxed_by_legacy_mode(self):
        for defect in ("gap", "duplicate", "backwards", "first", "last", "bool", "float", "wrongPid"):
            raw = timeline(8, [1024, 9216, 3072])
            rows = raw["samples"]
            if defect == "gap":
                rows[-1]["atNs"] = rows[1]["atNs"] + 50_000_001
            elif defect in ("duplicate", "backwards"):
                rows[1]["atNs"] = rows[0]["atNs"] - int(defect == "backwards")
            elif defect == "first":
                raw["releasedNs"] = rows[0]["atNs"] - 1
            elif defect == "last":
                raw["completedNs"] = rows[-1]["atNs"] + 1
            elif defect == "wrongPid":
                raw["pid"] = 9
            else:
                rows[0]["atNs"] = True if defect == "bool" else 1_000_000.0
            self.rss.write_text(json.dumps(raw))
            self.row["rawSha256"] = task_digest(self.folder, self.gc)
            with self.subTest(defect=defect), self.assertRaisesRegex(ValueError, "RSS"):
                self.check(legacy=True)

    def test_untimed_legacy_archive_requires_an_explicit_diagnostic_replay(self):
        del self.info["rssProtocol"]
        self.rss.write_text("[1024, 9216, 3072]")
        self.row["rawSha256"] = task_digest(self.folder, self.gc)
        with self.assertRaisesRegex(ValueError, "timestamps"):
            self.check(legacy=True)
        for field in ("firstSampleNs", "lastSampleNs", "maxGapNs", "peakAgeNs"):
            del self.row[field]
        with self.assertRaisesRegex(ValueError, "RSS sampling protocol"):
            self.check()
        self.check(legacy=True)

    def test_replay_checks_compiler_cadence_separately_even_with_updated_peak_and_digest(self):
        # The Gradle timeline remains complete and within the limit throughout.
        current = "/work/after/build/memory-temp"
        destination = "/work/results/2.5.0/0/after/indexed"
        options = f"-Xmx2048m, -Xlog:gc+init=info,gc=info:file={destination}/compiler-%p.log"
        parameters = self.report.read_text().removesuffix(CLEAN).replace("in-process", "daemon")
        outputs = daemon_report(True).replace("/tmp/", current + "/").replace("/build/full/", "/build/reflekt/")
        self.report.write_text(parameters + outputs + f"""  found daemon on port 17315 (50 ms old), trying to connect
  connected to the daemon
  starting the daemon as: /jdk/bin/java
  Kotlin compile daemon JVM options: [{options}]
""")
        marker = "kotlin-daemon.2026.hashed.17315.run"
        (self.probe / marker).touch()
        (self.folder.parent / "compiler-123.log").write_text("""[gc] Using Parallel
[gc,init] Version: 17.0.21+5
[gc,init] CPUs: 4
[gc,init] Heap Max Capacity: 2048M
""")
        self.info["compilerJvm"] = {"collector": "Parallel", "options": "-Xmx2048m, -Xlog:<probe>",
                                    "Version": "17.0.21+5", "CPUs": "4", "Heap Max Capacity": "2048M"}
        self.rss.write_text(json.dumps(timeline(8, [1024, 9216, 4096, 3072], step=50_000_000)))
        self.row.update(sampleCount=4, maxGapNs=50_000_000, lastSampleNs=151_000_000, peakAgeNs=100_000_000)
        compiler = self.folder / "compiler-rss-bytes.json"
        for excess in (0, 1):
            trace = timeline(123, [None, 31, 41, 12], shift=100, step=50_000_000)
            trace["samples"][-1]["atNs"] += excess
            compiler.write_text(json.dumps(trace))
            self.row["compiler"] = dict(pid=123, runFile=marker, sampleCount=3, peakRssBytes=41,
                                        firstSampleNs=51_000_100, lastSampleNs=151_000_100 + excess,
                                        maxGapNs=50_000_000 + excess, peakAgeNs=50_000_000 + excess)
            self.row["rawSha256"] = task_digest(self.folder, self.gc)
            if excess:
                with self.assertRaisesRegex(ValueError, "RSS sampling interval"):
                    self.check()
            else:
                self.check()

    def test_move_artifact_and_check_nonpeak_samples_and_probes(self):
        self.check()
        for file, value in ((self.rss, json.dumps(timeline(8, [1025, 9216, 3072]))), (self.probe / "before.ack", "stale"),
                            (self.probe / "retained.json", "{}"), (self.log, "GC(10) Pause Young\n")):
            saved = file.read_bytes()
            file.write_text(value)
            with self.subTest(file=file), self.assertRaises(ValueError):
                self.check()
            file.write_bytes(saved)

    def test_recompute_measurements_even_when_digest_matches(self):
        for key, wrong in (("peakRssBytes", 8192), ("sampleCount", 3.0), ("files", [SAMPLE]),
                           ("peakAgeNs", 0), ("maxGapNs", 1), ("firstSampleNs", 100), ("lastSampleNs", 250),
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
