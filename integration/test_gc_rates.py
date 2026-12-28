"""Cross-check raw profiler rates without changing allocation gate decisions."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest

from benchmark_typed import SUITE
from compare_budgets import decision, paired_interval, runtime_rows
from gc_rates import evidence, profiler_rate


def metric(values):
    total = 0.0
    for value in values:
        total += value
    return dict(rawData=[values], scoreUnit="MB/sec", score=total / len(values))


class GCRatesTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def test_jmh_137_reports_binary_megabytes_and_one_mean_per_fork(self):
        values = [0.002, 0.004] * 3
        self.assertAlmostEqual(0.003 * 1024**2, profiler_rate(metric(values), 6))
        for bad in (None, {}, dict(metric(values), scoreUnit="B/s"), dict(metric(values), score=9),
                    dict(metric(values), rawData=[values, values]), dict(metric(values), score=False),
                    metric(values[:-1]), metric([True] * 6), metric([-1.] * 6), metric([float("inf")] * 6),
                    metric([float("nan")] * 6), metric([1.e303] * 6)):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                profiler_rate(bad, 6)

    def run_data(self, side, rates):
        case = "invoke-1"
        result = dict(runtimePair="pair", caller={}, **{SUITE: {}})
        for engine in ("full", "reflekt"):
            # Separate JVMs for the Full control and the indexed operation.
            indexed = engine == "reflekt"
            ns = 5. if not indexed else 2. if side == "before" else 2.02
            raw = rates if indexed else [5000.] * len(rates)
            times = [ns] * len(raw)
            allocations = [ns * 5895 / 1e9] * len(raw)
            result[SUITE][engine] = ({case: (times, allocations)}, [])
            result["caller"][engine, case] = [0.] * len(raw)
            for i, rate in enumerate(raw):
                directory = self.root / side / SUITE / "forks" / str(i)
                directory.mkdir(parents=True, exist_ok=True)
                entry = dict(secondaryMetrics={"gc.alloc.rate": metric([rate / 1024**2] * 6)})
                (directory / f"{engine}-{case}.json").write_text(json.dumps([entry]))
        return result

    def test_profiler_rates_use_paired_jvms_and_a_separate_control_without_subtracting_it(self):
        before = self.run_data("before", [5600., 5900., 5800., 5700.])
        for changes in ([0, 0, 0, 0], [1, 2, 4, 8]):
            after = self.run_data("after", [a + b for a, b in zip([5600., 5900., 5800., 5700.], changes)])
            rows = runtime_rows(before, after, "standard", selection=SUITE)
            original = deepcopy(rows)
            result = evidence(self.root, SUITE, (before, after), rows, 6)
            item = result["diagnostics"][f"{SUITE} · reflekt invoke-1"]
            self.assertEqual(4, item["pairs"])
            self.assertEqual((0., 0.), item["callerBop"]["change95"])
            self.assertEqual(paired_interval(changes), item["profilerBps"]["change95"])
            self.assertAlmostEqual(5895., item["estimatedBps"]["before"])
            self.assertAlmostEqual(5750., item["profilerBps"]["before"])
            self.assertAlmostEqual(5000., item["control"]["profilerBps"]["before"])
            self.assertAlmostEqual(1.e-7, item["control"]["constantRateScaleBop"]["change"], delta=1.e-20)
            self.assertAlmostEqual(1.179e-7, item["gcBop"]["change"], delta=1.e-20)
            self.assertEqual(original, rows)
            self.assertFalse(decision(rows, "a", "b", "standard", SUITE)["met"])

    def test_nonzero_caller_in_one_fork_precludes_a_constant_rate_control(self):
        before = self.run_data("before", [5800.] * 4)
        after = self.run_data("after", [5800.] * 4)
        label = f"{SUITE} · reflekt invoke-1"
        def inspect():
            rows = runtime_rows(before, after, "standard", selection=SUITE)
            return evidence(self.root, SUITE, (before, after), rows, 6)
        after["caller"]["full", "invoke-1"][-1] = 8.
        self.assertNotIn("control", inspect()["diagnostics"][label])
        before["caller"]["reflekt", "invoke-1"][0] = 1.
        self.assertEqual({}, inspect()["diagnostics"])
        self.assertIn(label, inspect()["otherGcMisses"])
