from copy import deepcopy
import math
import unittest

from benchmark import JAVA, PROFILES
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

    def entry(self, op="Discovery.annotated", profile="standard"):
        forks, warmups, iterations, _, _ = PROFILES[profile]
        duration = {"standard": "1 s", "quick": "300 ms", "smoke": "100 ms"}[profile]
        samples = [[4 + i] * iterations for i in range(forks)]
        return dict(benchmark="perf." + op, jmhVersion="1.37", mode="avgt", threads=1, forks=forks,
                    warmupTime=duration, measurementTime=duration, warmupIterations=warmups, jvmArgs=JAVA[1:],
                    measurementIterations=iterations, warmupBatchSize=1, measurementBatchSize=1,
                    primaryMetric=dict(score=4 + (forks - 1) / 2, scoreUnit="ns/op", rawData=samples),
                    secondaryMetrics={"gc.alloc.rate.norm": dict(score=0, scoreUnit="B/op",
                                                                 rawData=[[0] * iterations for _ in range(forks)])})

    def test_detects_partial_duplicate_and_inconsistent_results(self):
        raw = [self.entry("Discovery." + op) for op in ("implementations", "annotated")]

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

    def test_settings_and_count_are_pinned_in_every_profile(self):
        for profile in PROFILES:
            row = self.entry("Receivers.invokePair", profile)
            row.update(threads=4, params={"count": "32"})

            def check(data):
                return collect([data], "receivers", "reflekt", 4, profile, {("Receivers.invokePair", 32)})[0]

            self.assertEqual(0, check(row)["bytes"])
            for field, altered in (("params", {"count": 32}), ("params", {"count": "32", "x": "1"}),
                                   ("params", {"count": "032"}), ("jvmArgs", ["-Xmx8g"]), ("jmhVersion", "0.0.0"),
                                   ("benchmark", "Receivers.invokePair"), ("measurementTime", "4 s"),
                                   ("measurementBatchSize", True), ("measurementIterations", 55), ("forks", 99)):
                with self.subTest(profile=profile, field=field), self.assertRaises(ValueError):
                    check(dict(row, **{field: altered}))

    def test_both_reported_means_must_match_every_raw_iteration(self):
        raw = [self.entry(), self.entry("Discovery.implementations")]

        def check(data):
            return collect(data, "discovery", "reflekt", 1, "standard")

        for field in ("primaryMetric", "gc.alloc.rate.norm"):
            initial = raw[0].get(field) or raw[0]["secondaryMetrics"][field]
            data, score = initial["rawData"], initial["score"]
            defects = [("rawData", None), ("score", None), ("rawData", data[:-1]),
                       ("rawData", [data[0][:-1], *data[1:]]), ("score", math.nextafter(score, math.inf)),
                       ("score", -1), ("score", False)]
            for bad in (7, float("nan"), False, "1"):
                defects.append(("rawData", [[bad, *data[0][1:]], *data[1:]]))
            for key, value in defects:
                changed = deepcopy(raw)
                metric = changed[0].get(field) or changed[0]["secondaryMetrics"][field]
                if value is None:
                    del metric[key]
                else:
                    metric[key] = value
                with self.subTest(metric=field, mutation=key, value=value), self.assertRaises(ValueError):
                    check(changed)
        raw[0]["primaryMetric"].update(rawData=[[0] * 6] * 3, score=0)
        with self.assertRaises(ValueError):
            check(raw)

    def test_jmh_aggregates_in_iteration_order_but_uncertainty_is_across_forks(self):
        row = self.entry()
        value = 0.0
        for _ in range(18):
            value += 0.1
        self.assertNotEqual(value / 18, 0.1)
        row["primaryMetric"].update(score=value / 18, rawData=[[0.1] * 6] * 3)
        row["secondaryMetrics"]["gc.alloc.rate.norm"].update(score=2, rawData=[[0] * 6, [2] * 6, [4] * 6])
        result, = collect([row], "discovery", "reflekt", 1, "standard", {("Discovery.annotated", None)})
        self.assertEqual(result["ns"], value / 18)
        self.assertAlmostEqual(result["bytesCI95"], 2 * 2.4841377, places=5)
