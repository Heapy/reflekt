from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_memory import report, same_settings
from scale_compilation import compilation, SAMPLE
from test_compiler_memory import API, CLEAN, EDIT, timeline


def daemon_report(clean):
    inputs = [API, SAMPLE] if clean else [SAMPLE]
    template = CLEAN.replace(f"    {API}\n    {SAMPLE}\n", "") if clean else EDIT
    classes = [("perf/" + Path(file).stem + ".class", [file]) for file in inputs]
    outputs = [*classes, ("META-INF/scale.kotlin_module", inputs)]
    lines = ["  Total compiler iteration: 1"]
    for output, files in outputs:
        lines.extend(["  Output:", "/tmp/scale/build/full/classes/kotlin/main/" + output, "Sources:"])
        lines.extend("/tmp/" + file for file in files)
    return template.replace("IN_PROCESS", "DAEMON") + "\n".join(lines) + "\n"


class DaemonSourcesTest(unittest.TestCase):
    def parse(self, text, clean):
        return compilation(text, "2.5.0", [API, SAMPLE], clean, daemon_project=Path("/tmp"))

    def test_require_the_daemon_and_both_module_and_class_outputs(self):
        for clean in (True, False):
            case = daemon_report(clean)
            self.assertEqual(self.parse(case, clean)["files"], [API, SAMPLE] if clean else [SAMPLE])
            with self.assertRaises(ValueError):
                compilation(case, "2.5.0", [API, SAMPLE], clean)
            for bad in (case.replace("DAEMON", "IN_PROCESS"), case.replace("iteration: 1", "iteration: 2"),
                        case.replace("/tmp/" + SAMPLE, "/other/" + SAMPLE, 1),
                        case.replace("/tmp/" + SAMPLE + "\n", SAMPLE + "\n"),
                        case.replace("Sample.class", "Sample.kt"), case.replace("scale.kotlin_module", "x.class"),
                        case.replace("Sample.class", "Sample.class\nSources:\n/tmp/Unexpected.kt"),
                        case + "/tmp/" + SAMPLE + "\n"):
                with self.subTest(clean=clean, bad=bad), self.assertRaises(ValueError):
                    self.parse(bad, clean)

    def test_edit_requires_an_ic_reason_even_when_the_jar_contains_the_expected_class(self):
        with self.assertRaises(ValueError):
            self.parse(daemon_report(False).replace(f"    {SAMPLE} <- was modified since last time\n", ""), False)


class DaemonIdentityTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.folder = Path(work.name)
        (self.folder / "instance").mkdir()
        self.marker = self.folder / "instance/kotlin-daemon.2026.hashed.17315.run"
        self.marker.touch()
        self.log = self.folder / "compiler-123.log"
        self.text = f"""  found daemon on port 17315 (50 ms old), trying to connect
  connected to the daemon
  Kotlin compile daemon JVM options: [-Xmx512m, --Xlog:gc+init=info,gc=info:file={self.folder}/compiler-%p.log, --XX:+UseParallelGC]
"""
        self.start = "  starting the daemon as: /jdk/bin/java org.jetbrains.kotlin.daemon.KotlinCompileDaemon\n"
        self.gc = """[0.006s][info][gc] Using Parallel
[0.006s][info][gc,init] Version: 17.0.21+5 (release)
[0.006s][info][gc,init] CPUs: 14 total, 2 available
[0.006s][info][gc,init] Heap Max Capacity: 512M
"""

    def test_compiler_samples_require_a_distinct_live_process_with_one_log_for_both_phases(self):
        from compiler_daemon import daemon_pid, daemon_peak
        self.assertIsNone(daemon_pid(self.folder, 42))
        self.log.write_text(self.gc)
        self.assertEqual(123, daemon_pid(self.folder, 42))
        self.assertEqual({"pid": 123, "peakRssBytes": 29, "sampleCount": 3},
                         daemon_peak(self.folder, 42, 123, [11, 29, 22], legacy=True))
        with self.assertRaises(ValueError):
            daemon_pid(self.folder, 123)
        for readings in ([], [3], [2, 0], [1, -3]):
            with self.assertRaises(ValueError):
                daemon_peak(self.folder, 42, 123, readings, legacy=True)
        with self.assertRaises(ValueError):
            daemon_peak(self.folder, 42, 999, [2, 8], legacy=True)
        (self.folder / "compiler-987.log").touch()
        with self.assertRaises(ValueError):
            daemon_pid(self.folder, 42)

    def test_compiler_boundary_samples_alone_cannot_certify_a_peak(self):
        from compiler_daemon import daemon_peak
        self.log.write_text(self.gc)
        with self.assertRaisesRegex(ValueError, "RSS"):
            daemon_peak(self.folder, 42, 123, [11, 22])

    def test_compiler_readings_follow_gradle_until_exit_starting_at_first_visibility(self):
        from compiler_daemon import daemon_peak
        self.log.write_text(self.gc)
        parent = timeline(42, [20, 40, 35, 18], step=50_000_000)

        def check(trace, clean=True):
            return daemon_peak(self.folder, 42, 123, trace, system="Linux", gradle=parent, clean=clean)

        clean = timeline(123, [None, 31, 31, 24], shift=100, step=50_000_000)
        edit = timeline(123, [32, 31, 31, 24], shift=100, step=50_000_000)
        self.assertEqual(50_000_000, check(clean)["peakAgeNs"])
        self.assertEqual(3, check(clean)["sampleCount"])
        self.assertEqual(150_000_000, check(edit, clean=False)["peakAgeNs"])
        for bad, first in ((clean, False), (edit, True), (dict(clean, pid=42), True),
                           (dict(clean, completedNs=149_000_000), True),
                           (dict(clean, firstPoll=True), True), (dict(clean, firstPoll=2), True),
                           (dict(clean, samples=clean["samples"][1:]), True),
                           (dict(clean, samples=clean["samples"][:-1]), True)):
            with self.subTest(trace=bad), self.assertRaises(ValueError):
                check(bad, first)
        for readings in ([None, 11, None, 22], [None, None, 11, 22], [None, 11, 22, None]):
            with self.subTest(readings=readings), self.assertRaises(ValueError):
                check(timeline(123, readings, shift=100, step=50_000_000))
        with self.assertRaisesRegex(ValueError, "out of step"):
            check(timeline(123, [None, 11, 22, 19], shift=-100, step=50_000_000))
        clean["samples"][-1]["atNs"] += 1
        with self.assertRaisesRegex(ValueError, "sampling interval"):
            check(clean)

    def test_match_the_compiler_connection_to_the_fork_log_and_port(self):
        from compiler_daemon import daemon_identity
        self.log.write_text(self.gc)
        clean = daemon_identity(self.start + self.text, self.folder, 123, 512, True)
        self.assertEqual(clean, daemon_identity(self.text, self.folder, 123, 512, False))
        self.assertEqual(self.marker.name, clean[0])
        self.assertEqual("Parallel", clean[1]["collector"])
        for bad in (self.start + self.text, self.text.replace("17315", "17316"), self.text + self.text,
                    self.text.replace("512m", "128m"), self.text.replace("compiler-%p", "other-%p")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                daemon_identity(bad, self.folder, 123, 512, False)
        for bad in ("truncated", self.gc * 2, self.gc.replace("Heap Max Capacity", "Heap Min Capacity")):
            self.log.write_text(bad)
            with self.assertRaises(ValueError):
                daemon_identity(self.text, self.folder, 123, 512, False)

    def test_cannot_pair_mixed_process_modes_or_compiler_settings(self):
        shared = dict(system="Darwin", architecture="arm64", kotlin="2.5.0", classes=32, heapMiB=2048,
                      jvm={"vm": "HotSpot"}, sources={"clean": "a", "incremental": "b"}, samplePauseMs=10)
        before = dict(shared, compilerJvm={"collector": "Parallel"})
        for after in (shared, dict(shared, compilerJvm={"collector": "G1"})):
            with self.assertRaises(ValueError):
                same_settings(dict(before=before, after=after))

    def test_report_labels_each_process_and_preserves_in_process_reports(self):
        sample = dict(peakRssBytes=2**20, before=dict(gcCount=7, gcTimeMs=3), after=dict(gcCount=9, gcTimeMs=17),
                      retained=dict(heapUsedBytes=72, nonHeapUsedBytes=31, gcCount=10, gcTimeMs=80))
        result = dict(clean=sample, incremental=sample)
        side = dict(kotlin="2.5.0", classes=2, revision="a", results=dict.fromkeys(("full", "indexed", "narrow"), result))
        rounds = [dict(before=side, after=side)]
        self.assertIn("in-process compiler", report(rounds))
        sample["compiler"] = dict(peakRssBytes=7 * 2**20)
        side["compilerJvm"] = {"collector": "Parallel"}
        rendered = report(rounds)
        self.assertIn("Gradle peak RSS | 1.00 | 1.00", rendered)
        self.assertIn("Kotlin daemon peak RSS | 7.00 | 7.00", rendered)
        self.assertIn("Gradle collections | 2.00 | 2.00", rendered)
        self.assertIn("Gradle GC time, ms | 14.00 | 14.00", rendered)
        self.assertNotIn("in-process compiler", rendered)
