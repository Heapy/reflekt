import unittest

from benchmark_matrix import collect, expected


class MatrixTest(unittest.TestCase):
    def test_exact_workloads(self):
        for engine in ("full", "lite", "reflekt", "reflektLite"):
            calls = expected("calls", engine)
            self.assertEqual(set(range(11)), {n for op, n in calls if op == "ArgumentCount.invoke"})
            self.assertEqual(engine in ("full", "reflekt"), ("AnnotationSearch.find", None) in calls)
            cache = {("Receivers.invokePair", n) for n in (1, 32, 256, 1024)}
            self.assertEqual(cache, expected("cache", engine))
            self.assertTrue(cache.issubset(expected("receivers", engine)))
            self.assertEqual(16, len(expected("receivers", engine)))

    def test_detects_partial_duplicate_and_inconsistent_results(self):
        raw = [
            {"benchmark": f"perf.Discovery.{op}", "threads": 1, "mode": "avgt", "warmupIterations": 4,
             "primaryMetric": {"score": 5, "scoreUnit": "ns/op", "rawData": [[4] * 6, [5] * 6, [6] * 6]},
             "secondaryMetrics": {"gc.alloc.rate.norm": {"score": 0, "scoreUnit": "B/op"}}}
            for op in ("implementations", "annotated")
        ]

        def check(entries):
            return collect(entries, "discovery", "reflekt", 1, "standard")

        self.assertAlmostEqual(2.4841377, check(raw)[0]["forkCI95"], places=5)
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            check(raw + raw)
        with self.assertRaisesRegex(ValueError, "Missing"):
            check(raw[:1])
        raw[1]["threads"] = 2
        with self.assertRaisesRegex(ValueError, "Inconsistent"):
            check(raw)
