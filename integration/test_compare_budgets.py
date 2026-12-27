import unittest

from compare_budgets import build_comparison, decision, fork_means, margin, median_margin, overhead, report, runtime, status
from benchmark_pair import check_daemons, trial_order


class BudgetsTest(unittest.TestCase):
    def test_control_drift_cannot_manufacture_a_failure_or_hide_a_regression(self):
        def revision(multiplier, drift):
            def builds(time):
                samples = [{"kotlinMs": time}] * 11
                return {"clean": samples, "incremental": samples}
            target = builds(200)
            target["size"] = {"dependencies": {"reflekt-runtime-1.jar": 100}, "indexCompressedBytes": 100}
            result = dict(platform="linux", java="17", scale=dict(full=builds(100), reflekt=target))
            for suite in ("api", "dispatch"):
                result[suite] = {}
                for engine in ("full", "lite", "reflekt", "reflektFull", "reflektLite"):
                    shift = multiplier if engine.startswith("reflekt") else drift
                    cases = {"invoke": ([x * shift for x in (9.99, 10, 10.01)], [8] * 3)}
                    if suite == "dispatch":
                        cases["direct"] = ([drift] * 3, [0] * 3)
                    result[suite][engine] = (cases, [10 * shift] * 21)
            return result

        before = revision(1, 1)
        for observed, control, raw in ((1.06, 1.06, "missed"), (1.01, .94, "met")):
            rows = report(before, revision(observed, control), "standard")
            for row in rows:
                if row["budget"] == "≤ +5%":
                    with self.subTest(metric=row["metric"], control=control):
                        self.assertEqual("incomparable", row["verdict"])
                        self.assertEqual(raw, row["rawVerdict"])
                        self.assertIsNotNone(row["controls"][0]["adjustedInterval"])
                elif row["unit"] == "B/op":
                    self.assertEqual("met", row["verdict"])
        rows = report(before, revision(1.10, 1), "standard")
        for row in rows:
            if row["budget"] == "≤ +5%":
                self.assertEqual("missed", row["verdict"])

    def test_interleaved_builds_resample_the_same_four_conditions_together(self):
        # Every round has the same relative improvement, even while the machine slows down.
        def revision(indexed, daemon):
            def measurements(time):
                samples = [{"kotlinMs": time * i, "wallMs": time * i + 55} for i in range(1, 12)]
                return {"clean": samples, "incremental": samples}
            control = measurements(100)
            candidate = measurements(indexed)
            candidate["size"] = {"jarBytes": 2048, "dependencies": {"reflekt-runtime-1.jar": 100}, "indexCompressedBytes": 100}
            return dict(platform="linux", java="17", daemon=daemon, scale=dict(full=control, reflekt=candidate))

        before, after = revision(300, 41), revision(240, 42)

        def clean():
            rows = {r["metric"]: r for r in report(before, after, "standard", builds_only=True)}
            self.assertEqual(rows["Application JAR"]["after"], 2)
            self.assertEqual(rows["Clean build wall time"]["before"], 1855)
            self.assertEqual(rows["One-file build wall time"]["before"], 1855)
            return rows["Clean Kotlin overhead"]

        historical = clean()
        self.assertEqual((0, 0), historical["interval"])
        self.assertEqual("met", historical["legacyVerdict"])
        outcome = decision([historical], "before", "after", "standard", "builds")
        self.assertFalse(outcome["met"])
        self.assertIn("independent daemon pairs", outcome["blockers"][0]["reason"])
        after["daemon"] = None
        with self.assertRaisesRegex(ValueError, "paired"):
            clean()
        before["daemon"] = None
        self.assertEqual("uncertain", clean()["verdict"])
        # Separate JVM starts do not share the build trial order.
        self.assertEqual("uncertain", status(median_margin(list(range(1, 12)), list(range(1, 12)), 1)))

    def test_control_drift_invalidates_the_build_comparison(self):
        baseline = [(2659, 880)] * 11
        drift = [(33596, 10495)] * 11
        self.assertEqual("incomparable", build_comparison(baseline, drift)["verdict"])
        self.assertEqual("incomparable", build_comparison(drift, baseline)["verdict"])
        self.assertEqual("met", build_comparison(baseline, [(1770, 900)] * 11)["verdict"])
        self.assertEqual("missed", build_comparison(baseline, [(2600, 880)] * 11)["verdict"])

    def test_control_drift_below_125_percent_can_hide_a_missed_clean_budget(self):
        baseline = [(3000, 1000)] * 11
        candidate = [(2187, 810)] * 11
        for paired in (False, True):
            with self.subTest(paired=paired):
                result = build_comparison(baseline, candidate, paired=paired)
                self.assertEqual("incomparable", result["verdict"])
                self.assertEqual("met", result["legacyVerdict"])
                self.assertEqual((-23, -23), result["interval"])
                control, = result["controls"]
                self.assertTrue(control["drift"])
                self.assertEqual("missed", control["adjustedVerdict"])
                self.assertEqual((300, 300), control["adjustedInterval"])

    def test_drift_never_turns_a_missed_or_noisy_overhead_into_a_pass(self):
        baseline = [(3000, 1000)] * 11
        result = build_comparison(baseline, [(2760, 1200)] * 11, paired=True)
        self.assertEqual("incomparable", result["verdict"])
        self.assertEqual("missed", result["legacyVerdict"])
        self.assertEqual("met", result["controls"][0]["adjustedVerdict"])

    def test_paired_runs_rotate_all_conditions_and_isolate_compilers(self):
        trials = [trial_order(i) for i in range(4)]
        for trial in trials:
            self.assertCountEqual(trial, [(r, e) for r in ("before", "after") for e in ("full", "reflekt")])
        for column in zip(*trials):
            self.assertEqual(len(set(column)), 4)
        pids = {}
        check_daemons(pids, "before", 14)
        check_daemons(pids, "after", 15)
        check_daemons(pids, "before", 14)
        with self.assertRaisesRegex(ValueError, "restart"):
            check_daemons(pids, "after", 16)
        with self.assertRaisesRegex(ValueError, "shared"):
            check_daemons({"before": 14}, "after", 14)

    def test_jvm_forks_are_the_independent_observations(self):
        samples = {"rawData": [[2, 4], [4, 6], [6, 8]]}
        self.assertEqual([3, 5, 7], fork_means(samples, (3, 0, 2, "1s", 0)))
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            fork_means(samples, (3, 0, 6, "1s", 0))
        self.assertEqual("uncertain", status(margin([3, 5, 7], [5, 6, 7], 1.05)))
        self.assertEqual("missed", status(margin([10] * 3, [11] * 3, 1.05)))
        self.assertEqual("met", status(margin([10] * 3, [10.5] * 3, 1.05)))
        self.assertEqual("unmeasured", status(margin([10], [11], 1.05)))

    def test_subtracts_the_control_for_each_revision(self):
        before = [(300, 100), (310, 110), (305, 105)]
        after = [(330, 200), (370, 240), (380, 250)]
        self.assertEqual(200, overhead(before))
        self.assertEqual(130, overhead(after))
        self.assertEqual((-10, -10), median_margin(before, after, 0.7, overhead))

    def test_runtime_counts_the_whole_transitive_reflekt_footprint(self):
        self.assertEqual(110, runtime({"dependencies": {"runtime-1.jar": 110, "kotlin-stdlib-1.jar": 33}}))
        jars = {"reflekt-runtime-1.jar": 10, "reflekt-core-1.jar": 100, "reflekt-extra-1.jar": 5}
        self.assertEqual(115, runtime({"dependencies": jars}))
        with self.assertRaisesRegex(ValueError, "Missing runtime"):
            runtime({"dependencies": {"reflekt-core-1.jar": 50}})


if __name__ == "__main__":
    unittest.main()
