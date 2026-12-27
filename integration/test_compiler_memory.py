"""Negative controls for the Gradle/K2 process probe."""
import unittest

from compiler_memory import SAMPLE, compilation, memory, rss_kib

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


class CompilerMemoryTest(unittest.TestCase):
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
        samples = [1536, 4096, 2048]
        result = memory(before, after, retained, samples, "GC(4) Pause Full (System.gc())")
        self.assertEqual(4096, result["peakRssBytes"])
        self.assertEqual(120, result["retained"]["heapUsedBytes"])
        for bad in [dict(retained, **mutation) for mutation in (
                {"gcCount": 3}, {"started": 12}, {"pid": 32}, {"heapUsedBytes": 0},
                {"nonHeapUsedBytes": -1})]:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                memory(before, after, bad, samples, "GC(4) Pause Full (System.gc())")
        for bad in ([], [0], [1], [1, -1]):
            with self.assertRaises(ValueError):
                memory(before, after, retained, bad, "GC(4) Pause Full (System.gc())")
        with self.assertRaises(ValueError):
            memory(before, after, retained, samples, "GC(4) Pause Young")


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
