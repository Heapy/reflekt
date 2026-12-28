from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest

from benchmark_borrowed import CASES, ENGINES, SHARDS, SIDES, trials
from borrowed_checks import unsupported
from compare_budgets import decision


def fixture():
    return {(engine, case): [None if unsupported(side, engine, case) else
                             ([10.] * 12, [12.] * 12, [12.] * 12) for side in SIDES]
            for engine in ENGINES for case in CASES}


class BorrowedBudgetsTest(unittest.TestCase):
    def test_require_all_pairs_with_both_allocation_probes(self):
        from compare_budgets import borrowed_rows
        data = fixture()
        rows = borrowed_rows(data, "standard")
        outcome = decision(rows, "a", "b", "standard", "borrowed")
        self.assertEqual(126, outcome["checked"])
        self.assertTrue(outcome["met"])
        self.assertEqual(42, sum(row.get("source") == "ThreadMXBean" for row in rows))
        self.assertEqual(42, sum(row.get("source") == "JMH GC" for row in rows))
        self.assertEqual(42, sum("controls" in row for row in rows))
        for key in (("reflekt", "arity3"), ("reflektLite", "arity10"), ("lite", "bounded")):
            for index in range(3):
                bad = deepcopy(data)
                bad[key][1][index].pop()
                with self.subTest(key=key, index=index), self.assertRaises(ValueError):
                    borrowed_rows(bad, "standard")
        for key in (("reflekt", "widen"), ("reflektLite", "widenMore")):
            bad = deepcopy(data)
            bad[key][0] = bad[key][1]
            with self.assertRaises(ValueError):
                borrowed_rows(bad, "standard")
        del data["reflekt", "arity3"]
        with self.assertRaises(ValueError):
            borrowed_rows(data, "standard")

    def test_gate_catches_a_slow_eager_path_and_one_allocating_adapter(self):
        from compare_budgets import borrowed_rows
        data = fixture()
        data["reflekt", "arity3"][1][0][:] = [12.] * 12
        data["reflektLite", "arity10"][1][2][:] = [13.] * 12
        data["reflektLite", "varargMore"][1][1][:] = [12.000001] * 12
        rows = borrowed_rows(data, "standard")
        result = decision(rows, "a", "b", "standard", "borrowed")
        self.assertFalse(result["met"])
        self.assertEqual({"met": 123, "missed": 3}, result["counts"])
        self.assertEqual({("borrowed · reflekt arity3", None),
                          ("borrowed · reflektLite arity10", "ThreadMXBean"),
                          ("borrowed · reflektLite varargMore", "JMH GC")},
                         {(b["metric"], b.get("source")) for b in result["blockers"]})
        data["full", "arity3"][1][0][:] = [12.] * 12
        controls = decision(borrowed_rows(data, "standard"), "a", "b", "standard", "borrowed")
        self.assertEqual(1, controls["counts"]["incomparable"])

    def test_preview_cannot_certify_any_budget(self):
        from compare_budgets import borrowed_rows
        data = fixture()
        for pair in data.values():
            for sample in pair:
                if sample:
                    for metric in sample:
                        del metric[1:]
        outcome = decision(borrowed_rows(data, "smoke"), "a", "b", "smoke", "borrowed")
        self.assertFalse(outcome["met"])
        self.assertEqual({"preview": 126}, outcome["counts"])

    def test_missing_or_unmeasured_shard_cannot_reuse_a_green_result(self):
        from compare_budgets import compare_borrowed
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            result = folder / "budget-status.json"
            result.write_text('{"met":true}')
            with self.assertRaises((ValueError, FileNotFoundError)):
                compare_borrowed(folder, "a", "b", "standard")
            self.assertFalse(result.exists())

    def test_replay_checks_shapes_order_and_exact_fork_count_before_reading_measurements(self):
        from benchmark_borrowed import validate_plan
        cases = SHARDS["small"]
        plan = json.loads(json.dumps(list(trials(cases, "standard"))))
        validate_plan(plan, cases, "standard")
        reordered = deepcopy(plan)
        reordered[0][0][2].reverse()
        for bad in ([], plan[:-1], list(reversed(plan)), reordered):
            with self.assertRaises(ValueError):
                validate_plan(bad, cases, "standard")
        with self.assertRaises(ValueError):
            validate_plan(plan, SHARDS["bounds"], "standard")
