import unittest

from performance_review import receiver_table, size_table


def receiver(side, bci):
    profile = dict(sites=[dict(bci=bci)], target="virtual")
    return dict(side=side, engine="reflektLite", classes=32, bytesPerOp=64, standalone=profile,
                processPauses={"Young": 4, "Cleanup": 1}, **profile)


class ReviewTest(unittest.TestCase):
    def test_jit_pairs_follow_revision_and_only_match_the_corresponding_worker_and_engine(self):
        readings = [dict(receiver("after", 19), pairRefusal={"bci": 31}), receiver("before", 75)]
        reports = {"jit": {"observations": readings}}
        original = dict(scope="cache-32", metric="cache · reflektLite invokePair-32-1", unit="ns/op",
                        source=None, state="repeated miss")
        others = [dict(original, state="met", **change) for change in (
            dict(scope="all"), dict(metric="cache · reflekt invokePair-32-1"),
            dict(metric="cache · reflektLite invokePair-32-16"), dict(unit="B/op", source="JMH GC"))]
        self.assertIn("| unmeasured |", receiver_table(reports, others)[-2])
        self.assertIn("| repeated miss | virtual 75 → unavailable | virtual 75 → virtual 19 | 64 → 64 | 4 → 4 |",
                      receiver_table(reports, [original, *others])[-2])

    def test_missing_and_duplicate_jit_revisions_cannot_fill_a_pair(self):
        baseline = receiver("before", 75)
        for rows in ([], [baseline], [baseline, baseline], [baseline, dict(receiver("after", 19), classes=1)]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                receiver_table({"jit": {"observations": rows}}, [])

    def test_full_workloads_keep_separate_peaks_and_exact_dex_counts(self):
        heap = dict(classes=1024, width=1, engine="reflekt", touched=1024, metric="Live heap",
                    unit="KiB", before=125, after=95, change95=(-36, -21))
        compiler = dict(model="indexed", task="clean", metric="Kotlin daemon peak RSS",
                        unit="MiB", before=999, after=901, change95=(-150, 6))
        reports = {
            "metadata": {"observations": [heap, dict(heap, touched=1, after=1234)]},
            "memory-daemon": {"2.5.0": {"observations": [compiler, dict(compiler, model="narrow", after=5678)]}},
            "dex": {"2.5.0": {"bytes": {"before": 120, "after": 111},
                              "compressedBytes": {"before": 91, "after": 89}}},
        }
        text = "\n".join(size_table(reports, ("2.5.0",)))
        self.assertIn("Live heap | KiB | 125.00 | 95.00 | -36.00 … -21.00", text)
        self.assertIn("Kotlin daemon peak RSS | MiB | 999.00 | 901.00 | -150.00 … +6.00", text)
        self.assertIn("Compressed DEX | B | 91 | 89 | —", text)
        self.assertNotIn("1234", text)
        self.assertNotIn("5678", text)
