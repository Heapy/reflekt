import unittest

from compare_budgets import fork_means, margin, median_margin, overhead, runtime, status


class BudgetsTest(unittest.TestCase):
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
