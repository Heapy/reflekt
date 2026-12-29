"""Negative controls for the Gradle/K2 process probe and timing reports."""
import os
from pathlib import Path
from subprocess import CompletedProcess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from benchmark_scale import compile_model
from compiler_memory import memory, rss_kib
from scale_compilation import SAMPLE, compilation

API = "scale/src/full/kotlin/Api.kt"
CLEAN = f"""Task ':scale:compileKotlin' finished in 1.0 s
  [KOTLIN] Kotlin compiler classpath: /tmp/kotlin-compiler-embeddable-2.5.0.jar
  Kotlin compiler args: -Xallow-no-source-files -classpath /tmp/kotlin-stdlib-2.5.0.jar:/tmp/kotlin-reflect-2.5.0.jar -d /classes
  Source changes: Unknown
  Non-incremental compilation will be performed: Unknown inputs changes
    {API}
    {SAMPLE}
  Finished executing kotlin compiler using IN_PROCESS strategy
"""
EDIT = CLEAN.replace(f"""Unknown
  Non-incremental compilation will be performed: Unknown inputs changes
    {API}
    {SAMPLE}""", f"""Known(modified=[/tmp/{SAMPLE}], removed=[], forDependencies=false)
    {SAMPLE} <- was modified since last time
  Incremental compilation completed""")


def timeline(pid, values, shift=0, step=10_000_000):
    rows = [None if value is None else dict(atNs=1_000_000 + i * step + shift, bytes=value)
            for i, value in enumerate(values)]
    result = dict(pid=pid, releasedNs=2_000_000, completedNs=(len(values) - 1) * step, samples=rows)
    if shift:  # The compiler follows each Gradle reading once visible.
        first = next(i for i, row in enumerate(rows) if row is not None)
        result.update(firstPoll=first, samples=rows[first:])
    return result


class BuildTimingEvidenceTest(unittest.TestCase):
    def compile(self, *reports, clean=True, engine="full", stale=False):
        with TemporaryDirectory() as work:
            project = Path(work)
            (project / "settings.gradle.kts").write_text(
                'kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")\n')
            for name in (SAMPLE, API.replace("full", "lite") if engine == "lite" else API):
                (project / name).parent.mkdir(parents=True)
                (project / name).touch()
            build = project / "scale/build" / engine
            build.mkdir(parents=True)
            (build / "classpath.txt").write_text("scale.jar")
            directory = project / "build/reports/kotlin-build"
            directory.mkdir(parents=True)
            if stale:
                previous = directory / "stale.txt"
                previous.write_text(CLEAN.replace("1.0 s", "9.0 s"))
                os.utime(previous, (2_000_000_000, 2_000_000_000))

            def invoke(command, **kwargs):
                if ":scale:scaleClasspath" in command:
                    for i, report in enumerate(reports):
                        (directory / f"{i}.txt").write_text(report)
                return CompletedProcess(command, 0, stdout="")

            with patch("benchmark_scale.subprocess.run", side_effect=invoke), \
                    patch("benchmark_scale.time.perf_counter", side_effect=[10, 12]):
                return compile_model(project, engine, clean, None)[1]["kotlinMs"]

    def test_only_one_fresh_report_is_eligible_even_if_an_old_file_has_a_later_mtime(self):
        with self.subTest(case="earlier mtime"):
            self.assertEqual(1000, self.compile(CLEAN, stale=True))
        with self.subTest(case="missing fresh report"), self.assertRaises(ValueError):
            self.compile(stale=True)
        with self.subTest(case="two fresh reports"), self.assertRaises(ValueError):
            self.compile(CLEAN, CLEAN)

    def test_clean_and_edit_require_the_expected_in_process_compiler_and_actual_sources(self):
        self.assertEqual(1000, self.compile(EDIT, clean=False))
        lite = CLEAN.replace("kotlin-reflect-", "kotlin-metadata-jvm-").replace("src/full", "src/lite")
        self.assertEqual(1000, self.compile(lite, engine="lite"))
        with self.subTest(case="wrong Lite dependency"), self.assertRaises(ValueError):
            self.compile(lite.replace("kotlin-metadata-jvm-2.5.0", "kotlin-metadata-jvm-2.4.21"), engine="lite")
        for bad in (EDIT, CLEAN.replace("IN_PROCESS", "DAEMON"), CLEAN.replace("2.5.0", "2.4.21"),
                    CLEAN.replace("kotlin-compiler-embeddable-2.5.0", "kotlin-compiler-embeddable-2.4.21"),
                    CLEAN.replace(API, "scale/src/full/kotlin/Other.kt")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.compile(bad)
        duplicate = EDIT.replace("    " + SAMPLE, f"    {SAMPLE} <- repeated\n    {SAMPLE}")
        with self.assertRaises(ValueError):
            self.compile(duplicate, clean=False)


class CompilerMemoryTest(unittest.TestCase):
    def test_windows_path_separators_preserve_the_same_compiler_and_file_checks(self):
        windows = EDIT.replace(":/tmp/", ";/tmp/").replace("/tmp/", "C:/tmp/").replace("/", "\\")
        self.assertEqual([SAMPLE], compilation(windows, "2.5.0", [API, SAMPLE], False)["files"])
        with self.assertRaises(ValueError):
            compilation(windows.replace("kotlin-stdlib-2.5.0", "kotlin-stdlib-2.4.21"), "2.5.0", [API, SAMPLE], False)

    def test_a_matching_compiler_does_not_prove_matching_application_dependencies(self):
        for artifact in ("kotlin-stdlib", "kotlin-reflect"):
            altered = CLEAN.replace(f"{artifact}-2.5.0.jar", f"{artifact}-2.4.21.jar")
            with self.subTest(artifact=artifact), self.assertRaises(ValueError):
                compilation(altered, "2.5.0", [API, SAMPLE], True)
        with self.assertRaises(ValueError):
            compilation(CLEAN.replace("kotlin-stdlib", "an-unrelated-module"), "2.5.0", [API, SAMPLE], True)

    def test_inventory_and_reason(self):
        clean = compilation(CLEAN, "2.5.0", [API, SAMPLE], True)
        edit = compilation(EDIT, "2.5.0", [API, SAMPLE], False)
        self.assertEqual([API, SAMPLE], clean["files"])
        self.assertEqual("Unknown inputs changes", clean["reason"])
        self.assertEqual([SAMPLE], edit["files"])
        self.assertEqual("was modified since last time", edit["reason"])

    def test_reject_incomplete_or_wrong_build_reports(self):
        for report in (CLEAN, EDIT + CLEAN, EDIT.replace("IN_PROCESS", "DAEMON"),
                       EDIT.replace("2.5.0", "2.4.21"), EDIT.replace("Incremental compilation completed", ""),
                       EDIT.replace("    " + SAMPLE, f"    {API} <- dependency\n    {SAMPLE}"),
                       EDIT.replace("    " + SAMPLE, f"    {SAMPLE} <- twice\n    {SAMPLE}"),
                       EDIT.replace("    " + SAMPLE, "    other/src/Foo.kt <- other\n    " + SAMPLE),
                       EDIT.replace("Known(", "Unknown("), EDIT.replace("was modified since last time", ""),
                       EDIT + "  Non-incremental compilation will be performed: compiler failure\n",
                       EDIT + "  Non-incremental compilation: unexpected full rebuild\n",
                       EDIT.replace("2.5.0.jar", "2.5.0.jar:/tmp/kotlin-compiler-embeddable-2.4.21.jar")):
            with self.subTest(report=report), self.assertRaises(ValueError):
                compilation(report, "2.5.0", [API, SAMPLE], False)
        with self.assertRaises(ValueError):
            compilation(CLEAN, "2.5.0", [SAMPLE], True)

    def test_lost_clean_or_extra_edit(self):
        for report in (CLEAN + "  Incremental compilation completed\n",
                       CLEAN.replace("    " + API, "    " + SAMPLE),
                       CLEAN.replace("Unknown inputs changes", ""),
                       CLEAN.replace("Source changes: Unknown", "Source changes: Known(modified=[A.kt])")):
            with self.subTest(report=report), self.assertRaises(ValueError):
                compilation(report, "2.5.0", [API, SAMPLE], True)

    def test_current_resident_pages_only(self):
        proc = "VmHWM:\t999 kB\nVmRSS:\t 123 kB\nRssAnon:\t 77 kB\n"
        self.assertEqual(123, rss_kib(proc, "Linux"))
        self.assertEqual(456, rss_kib(" 456\n", "Darwin"))
        for raw in ("VmHWM: 42 kB", "VmRSS: 0 kB", "VmRSS: 12 MB", proc * 2):
            with self.assertRaises(ValueError):
                rss_kib(raw, "Linux")
        for raw in ("", "0", "1\n2", "123 kB"):
            with self.assertRaises(ValueError):
                rss_kib(raw, "Darwin")

    def test_daemon_and_gc_evidence(self):
        before = dict(pid=31, started=11, heapUsedBytes=100, nonHeapUsedBytes=30, gcCount=2, gcTimeMs=4)
        after = dict(before, heapUsedBytes=200, gcCount=3)
        retained = dict(after, heapUsedBytes=120, gcCount=4)
        samples = timeline(31, [1536, 4096, 2048])
        result = memory(before, after, retained, samples, "GC(4) Pause Full (System.gc())", system="Linux")
        self.assertEqual(4096, result["peakRssBytes"])
        self.assertEqual(120, result["retained"]["heapUsedBytes"])
        for bad in [dict(retained, **mutation) for mutation in (
                {"gcCount": 3}, {"started": 12}, {"pid": 32}, {"heapUsedBytes": 0},
                {"nonHeapUsedBytes": -1}, {"heapUsedBytes": True}, {"gcCount": 4.0},
                {"gcTimeMs": 4.0}, {"pid": 31.0})]:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                memory(before, after, bad, samples, "GC(4) Pause Full (System.gc())", system="Linux")
        for bad in ([], [0], [1], [1, -1], [2, 0, 3], [True, 4096, 2], [1024.0, 2048, 2], [1234, float("nan"), 2]):
            with self.assertRaises(ValueError):
                memory(before, after, retained, timeline(31, bad), "GC(4) Pause Full (System.gc())", system="Linux")
        for invalid in ("GC(4) Pause Young", "System.gc() disabled", "GC(3) Pause Young (System.gc())"):
            with self.subTest(gc=invalid), self.assertRaises(ValueError):
                memory(before, after, retained, samples, invalid, system="Linux")


class PairingTest(unittest.TestCase):
    def test_rounds_balance_the_order_for_every_engine(self):
        from compiler_memory import schedule
        for label in ("full", "indexed", "narrow"):
            first = [side for name, side in schedule(0) if name == label]
            self.assertEqual(["before", "after"], first)
            self.assertEqual(first[::-1], [side for name, side in schedule(1) if name == label])
        self.assertEqual(6, len(set(schedule(2))))

    def test_refuses_to_compare_different_software_or_heap_settings(self):
        from compiler_memory import same_settings
        a = dict(system="Darwin", architecture="arm64", kotlin="2.5.0", classes=32, heapMiB=2048,
                 jvm={"vm": "HotSpot"}, sources={"clean": "a", "incremental": "b"}, samplePauseMs=10)
        pair = dict(before=a, after=dict(a, revision="changed"))
        self.assertEqual(same_settings(pair), a)
        for key in a:
            with self.subTest(key=key), self.assertRaises(ValueError):
                same_settings(dict(before=a, after={**a, key: "different"}))

    def test_reports_median_of_whole_rounds_and_rejects_an_unpaired_case(self):
        from compiler_memory import comparison
        result = comparison([10, 12, 14], [12, 14, 16])
        self.assertEqual((12, 14, (2, 2)), result)
        self.assertIsNone(comparison([1], [2])[2])
        with self.assertRaises(ValueError):
            comparison([10, 12], [12])

    def test_assessment_keeps_distinct_process_peaks_and_unrounded_paired_changes(self):
        from compiler_memory import ENGINES, report

        def revision(n):
            task = dict(peakRssBytes=n << 20, compiler=dict(peakRssBytes=(40 - n) << 20),
                        retained=dict(heapUsedBytes=12345, nonHeapUsedBytes=7654),
                        before=dict(gcCount=1, gcTimeMs=4), after=dict(gcCount=3, gcTimeMs=12))
            return dict(revision=str(n), classes=1000, kotlin="2.5.0", compilerJvm={},
                        results={key: dict(clean=task, incremental=task) for key in ENGINES})

        rounds = [dict(before=revision(n), after=revision(n + 2)) for n in (10, 12, 14)]
        rows = []
        self.assertEqual(report(rounds), report(rounds, observations=rows))
        clean = {r["metric"]: r for r in rows if r["model"] == "indexed" and r["task"] == "clean"}
        self.assertEqual((2, 2), clean["Gradle peak RSS"]["change95"])
        self.assertEqual((-2, -2), clean["Kotlin daemon peak RSS"]["change95"])
        self.assertEqual(12345 / 2**20, clean["Live heap"]["after"])
        self.assertEqual(8, clean["Gradle GC time"]["before"])
        self.assertEqual("ms", clean["Gradle GC time"]["unit"])
