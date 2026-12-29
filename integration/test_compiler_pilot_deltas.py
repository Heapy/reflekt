from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_pilot_deltas import compare, read_ledger, replay, require_campaign


def pilot(name, states):
    def row(index, state):
        trials = {name: {"status": state}} if state else {}
        credit = dict(profile=name, witness="application") if state == "value_change" else None
        return dict(id=str(index), observations=trials, credit=credit)

    return [row(i, state) for i, state in enumerate(states)]


class PilotDeltasTest(unittest.TestCase):
    def test_campaign_requires_a_gate_eligible_complete_baseline(self):
        summary = dict(current_score={"eligible": True}, planned_sites=7, paired_sites=7)
        options = dict(hybrid=3, shards=2, max_sites=None, per_site=None)
        require_campaign(options, summary)
        for rejected in (dict(summary, planned_sites=6), dict(summary, current_score={"eligible": False})):
            with self.assertRaises(ValueError):
                require_campaign(options, rejected)
        for key in ("pilot_sites", "pilot", "max_sites", "per_site"):
            with self.assertRaises(ValueError):
                require_campaign(dict(options, **{key: 1}), summary)

    def test_campaign_tracks_new_coverage_and_never_credits_an_existing_witness_twice(self):
        baseline = pilot("original", ["value_change", "survived", None, "value_change"])
        for row, state in zip(baseline, ["credited", "exhausted", "one_version", "credited"]):
            row["availability"] = state
        fresh = pilot("new", ["value_change", "value_change", "value_change", None])
        extra = pilot("other", [None, "value_change", None, None])
        actual = compare([baseline], [fresh, extra], campaign=True)
        self.assertEqual((actual["historical_credits"], actual["denominator"], actual["compared"]), (2, 4, 3))
        self.assertEqual(actual["counts"], dict(added=2, retained=1))
        self.assertEqual(actual["previously_untested"], ["2"])
        self.assertEqual(actual["sites"]["2"]["availability"], "one_version")
        self.assertEqual(actual["sites"]["2"]["before"], [])
        self.assertEqual(len(actual["sites"]["1"]["witnesses"]), 2)
        only = pilot("coverage", [None, None, "value_change", None])
        self.assertEqual(compare([baseline], [only], campaign=True)["counts"], {"added": 1})
        with self.assertRaises(ValueError):
            compare([baseline, baseline], [fresh], campaign=True)
        with self.assertRaises(ValueError):
            compare([baseline], [pilot("empty", [None] * 4)], campaign=True)

    def test_only_shared_tested_ids_count_and_an_existing_witness_anywhere_prevents_a_gain(self):
        old = pilot("previous", ["survived", "survived", "value_change", "compiler_error", "value_change", None, None])
        other = pilot("second", [None, "value_change", None, None, None, None, None])
        fresh = pilot("new", ["value_change", "value_change", "survived", "application_error", None, "value_change", None])
        overlapping = pilot("additional", ["value_change", None, None, None, None, None, None])
        actual = compare([old, other], [fresh, overlapping])
        self.assertEqual((actual["denominator"], actual["compared"]), (7, 4))
        self.assertEqual(actual["counts"], dict(added=1, retained=1, lost=1, uncredited=1))
        self.assertEqual(actual["before_only"], ["4"])
        self.assertEqual(actual["after_only"], ["5"])
        self.assertEqual(len(actual["sites"]["0"]["witnesses"]), 2)
        self.assertEqual(actual["sites"]["1"]["state"], "retained")
        self.assertEqual(actual["sites"]["3"]["before"], [["previous", "compiler_error"]])

    def test_different_reordered_or_disjoint_populations_fail(self):
        base = pilot("a", ["survived", None])
        for rows in (base[::-1], base[:-1], base[:1] * 2, [], pilot("b", [None, "value_change"])):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                compare([base], [rows])

    def test_reject_an_evidence_checkout_and_reread_the_pinned_ledger(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaises(ValueError):
                replay("plan", root, root, "bundle", "results", "summary")
            path = root / "profile-results.json"
            path.write_bytes(b"[]")
            pin = sha256(path.read_bytes()).hexdigest()
            self.assertEqual(read_ledger(root, pin), [])
            path.write_bytes(b"[{}]")
            with self.assertRaises(ValueError):
                read_ledger(root, pin)
