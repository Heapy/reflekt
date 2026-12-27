import unittest
from metadata_profile import histogram, observed, schedule, widths, compare


class ProfileTest(unittest.TestCase):
    def test_histogram_requires_complete_totals_and_keeps_engine_live_bytes_separate(self):
        rows = ("   1:  12  640  [B (java.base@17)\n"
                "   2:  2   128  io.heapy.reflekt.index.TypeEntry\n"
                "   3:  1    64  kotlin.reflect.jvm.internal.KClassImpl\n"
                "Total   15    832\n")
        self.assertEqual(histogram(rows), {
            "heap": 832, "instances": 15, "reflekt": 128, "full": 64, "lite": 0, "entries": 2})
        for invalid in ("", rows[:-11], rows.replace("640", "639"), rows + rows):
            with self.assertRaises(ValueError):
                histogram(invalid)

    def test_forks_and_observers_cannot_be_interchanged(self):
        text = "OPENED 2\nLOAD 30\nFIRST [100, 8]\nREPEAT [7, 6]\n"
        self.assertEqual([100, 8], observed(text, 2, 2, False)["first"])
        for bad in (text.replace("OPENED 2", "OPENED 3"), text.replace("7, 6", "6"),
                    text.replace("100", "-1"), text + text, "BEFORE\n" + text):
            with self.assertRaises(ValueError):
                observed(bad, 2, 2, False)
        with self.assertRaises(ValueError):
            observed(text, 2, 2, True)

    def test_orders_balance_the_first_revision_and_each_pair_is_contiguous(self):
        first = schedule(0)
        second = schedule(1)
        self.assertNotEqual(first, second)
        self.assertEqual(set(first), set(second))
        for order, leader in ((first, "before"), (second, "after")):
            for left, right in zip(order[::2], order[1::2]):
                self.assertEqual(left[0], right[0])
                self.assertEqual(leader, left[1])
                self.assertNotEqual(left[1], right[1])

    def test_histograms_and_file_observer_agree_on_touched_classes(self):
        baseline = "   1:  12  640  [B\nTotal 12 640\n"
        used = "   1:   2   96  io.heapy.reflekt.index.TypeEntry\nTotal 2 96\n"
        timings = "OPENED 2\nLOAD 30\nFIRST [100, 8]\nREPEAT [7, 6]\n"
        result = observed("BEFORE\n" + baseline + "AFTER\n" + used + timings, 2, 2, True)
        self.assertEqual(-544, result["liveBytes"])
        with self.assertRaises(ValueError):
            observed("BEFORE\n" + baseline + "AFTER\n" + baseline + timings, 2, 2, True)

    def test_each_histogram_including_observer_warmup_forced_a_full_collection(self):
        from metadata_profile import gc_pauses
        line = "[0.211s][info][gc] GC(0) Pause Full (Heap Inspection Initiated GC) 1M->1M(256M) 4.806ms\n"
        self.assertEqual([4.806] * 3, gc_pauses(line * 3, True))
        self.assertEqual([], gc_pauses("[0.1s][info][gc] Using G1\n", False))
        for log, memory in (("", False), (line, False), (line * 2, True),
                            (line.replace("4.806ms", "missing") * 3, True)):
            with self.assertRaises(ValueError):
                gc_pauses(log, memory)

    def test_changed_observation_jar_cannot_be_attributed_to_the_measured_revision(self):
        import tempfile
        from pathlib import Path
        from metadata_profile import verify_classpath
        from benchmark_inputs import resolved_jars
        with tempfile.TemporaryDirectory() as folder:
            jar = Path(folder) / "scale.jar"
            jar.write_bytes(b"fixture")
            row = dict(runtimeJars=[], setupBuild=dict(application=resolved_jars(str(jar), jar.name)[0]))
            verify_classpath(str(jar), row)
            jar.write_bytes(b"mutated")
            with self.assertRaises(ValueError):
                verify_classpath(str(jar), row)

    def test_variants_keep_the_same_number_of_methods_across_cardinalities(self):
        self.assertEqual(0, widths(1).count("fun extra"))
        self.assertEqual(63, widths(64).count("fun extra"))
        with self.assertRaises(ValueError):
            widths(0)

    def test_reports_a_paired_interval_only_on_independent_rounds(self):
        self.assertEqual((None, 2, 4), compare([2], [4]))
        self.assertEqual(((2, 2), 5, 7), compare([3, 5, 7], [5, 7, 9]))
        with self.assertRaises(ValueError):
            compare([3, 4], [3])
