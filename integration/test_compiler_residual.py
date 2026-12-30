from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_mutation.plan import VERSIONS
from compiler_residual import bounds, conclusive, selection
from test_compiler_profile_grade import report


def site(key, state="untried", status="survived", remaining=("selectors", "enums")):
    return dict(id=key, availability=state, credit=None, observations={"keys": {"status": status}},
                paired=["keys", *remaining])


class ResidualTest(unittest.TestCase):
    def test_select_whole_untested_sets_and_charge_multi_stage_profiles(self):
        rows = [site("a"), site("b", "credited"), site("c", "blocked"),
                site("d", remaining=("selectors",)), site("e", remaining=("parent-rows", "enums")),
                site("f", "exhausted", remaining=()), site("g")]
        selected = selection(rows, 2, 2, lambda r: r["id"] != "g")
        self.assertEqual(selected, [dict(rows[0], planned=["enums", "selectors"])])
        self.assertNotIn("planned", rows[0])
        self.assertEqual(selection(rows, 1, 1, bool), [dict(rows[3], planned=["selectors"])])

    def test_partial_evidence_never_closes_a_site(self):
        rows = [site("a"), site("b")]
        planned = selection(rows, 2, 2, bool)
        results = {"a": {"enums": report()}, "b": {"enums": {"status": "survived"}}}
        with self.assertRaises(ValueError):
            bounds(rows, planned, results, bool, None)
        with self.assertRaises(ValueError):
            bounds(rows, planned, {"a": results["a"]}, bool, None)
        planned[1]["planned"] = ["enums"]
        with self.assertRaises(ValueError):
            bounds(rows, planned, results, bool, None)

    def test_reopen_ambiguous_prior_and_fresh_trials_and_all_failures_in_sensitivity_bound(self):
        ledger = [site("a"), site("b", status="application_error"), site("c"), site("d"),
                  site("e", "exhausted", "compiler_error", ()), site("f", "exhausted", "report_error", ()),
                  site("g", "one_version"), site("h", "credited")]
        prior = lambda row: row["id"] != "f"
        rows = selection(ledger, 2, 2, prior)
        trials = {row["id"]: {name: {"status": "survived"} for name in row["planned"]} for row in rows}
        trials["c"] = {"enums": report()}
        trials["d"]["selectors"] = {"status": "timed_out"}
        result = bounds(ledger, rows, trials, prior, lambda key, t: conclusive(t, Path(key)))
        self.assertEqual(result["residual"], dict(witness=1, exhausted=2, unresolved=1))
        self.assertEqual((result["denominator"], result["paired"], result["prior_exhausted"]), (8, 7, 1))
        self.assertEqual((result["ceiling"], result["clean_only_ceiling"]), (4, 6))
        self.assertEqual((result["minimum"], result["target"]), (4, 7))
        self.assertNotIn("passed", result)

    def test_missing_and_resource_failure_logs_remain_open(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            versions = {v: dict(status="compiler_error", exit=2) for v in VERSIONS}
            trial = {"enums": {"status": "compiler_error", "versions": versions}}
            for version in VERSIONS:
                self.assertFalse(conclusive(trial, root))
                log = root / "enums" / version / "marked" / "source.log"
                log.parent.mkdir(parents=True)
                log.write_text("synthetic compiler error")
            self.assertTrue(conclusive(trial, root))
            for change in (dict(exit=137), dict(exit=-9), dict(failure="java_heap_space"), dict(status="survived")):
                original = versions[VERSIONS[0]]
                versions[VERSIONS[0]] = original | change
                self.assertFalse(conclusive(trial, root))
                versions[VERSIONS[0]] = original
            log.write_text("java.lang.StackOverflowError")
            self.assertFalse(conclusive(trial, root))
            for status in ("version_disagreement", "timed_out", "harness_error", "report_error", "unstable"):
                self.assertFalse(conclusive({"enums": {"status": status}}, root))
