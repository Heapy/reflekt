from copy import deepcopy
from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from compiler_incremental_score import VERSIONS
from compiler_mutation.plan import digest
from compiler_observability import map_sites
from compiler_witness_review import histories, pilot_leads, review
from test_compiler_incremental_score import inspect, inventory, trial


def pinned(path, value):
    data = json.dumps(value).encode()
    path.write_bytes(data)
    return path, sha256(data).hexdigest()


class HistoricalPilotTest(unittest.TestCase):
    def setUp(self):
        self.base = inventory(("read", "ab", "AB"), ("move", "c", "CD"))
        self.before = [trial("a", "value_change", True), trial("b", "survived"), trial("c")]
        self.rows = [dict(id=k, witnesses={"reader"} if k == "a" else set()) for k in "abc"]
        self.campaign = dict(purpose="survivor-triage-no-score", plan=digest(self.base[0]), denominator=3,
                             bundle="frozen", results="ledger", summary="summary", uncredited=2, sites=[
                                 dict(id="b", trials={"reader": "survived"}, availability="exhausted"),
                                 dict(id="c", trials={}, availability="no_hits"),
                             ])

    def comparison(self, name):
        after = [trial("a", profile=name), trial("b", "value_change", True, name),
                 trial("c", "value_change", True, name)]
        report = inspect(self.base, self.base, [self.before], [after])
        report["evidence"] = [
            dict(side="base", kind="campaign", **{k: self.campaign[k] for k in ("bundle", "results", "summary")}),
            dict(side="head", kind="pilot", bundle=name, results="pilot-ledger", summary="pilot-summary"),
        ]
        return report

    def test_merge_across_hosts_by_position_and_report_mixed_pairs_separately(self):
        first, second = self.comparison("reader"), self.comparison("other")
        second["head"] = "another-host"
        second["first_witnesses"][1]["state"] = "mixed"
        second["first_witness_counts"] = {"other_profile_survived": 1, "mixed": 1}
        result = pilot_leads(self.campaign, self.rows, {"y": second, "x": first})
        self.assertEqual(result["distinct"], 2)
        self.assertEqual(result["availability"], {"exhausted": 1, "no_hits": 1})
        self.assertEqual(result["positions"], [
            dict(id="b", profiles=["other", "reader"], reports=["x", "y"]),
            dict(id="c", profiles=["reader"], reports=["x"]),
        ])
        self.assertEqual(result["mixed"], [dict(id="c", profiles=["other"], report="y")])

    def test_incomplete_or_different_sources_cannot_supply_a_lead(self):
        good = self.comparison("reader")
        for field, value in [("base", "unrelated"), ("purpose", "wrong"), ("inventory", 2),
                             ("categories", {"unchanged": 2, "modified": 1}), ("previous_witnesses", []),
                             ("evidence", good["evidence"][:1]), ("first_witnesses", good["first_witnesses"] * 2)]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                pilot_leads(self.campaign, self.rows, {"x": dict(good, **{field: value})})
        for index, field in [(0, "bundle"), (0, "results"), (0, "summary"), (1, "kind"), (1, "side")]:
            altered = deepcopy(good)
            altered["evidence"][index][field] = "wrong"
            with self.subTest(index=index, field=field), self.assertRaises(ValueError):
                pilot_leads(self.campaign, self.rows, {"x": altered})
        for field, value in [("base", "a"), ("head", "wrong"), ("previous", {}), ("current", []), ("current", "x")]:
            altered = deepcopy(good)
            altered["first_witnesses"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                pilot_leads(self.campaign, self.rows, {"x": altered})

    def test_pins_and_method_match_are_required_and_only_the_head_can_confirm(self):
        head = inventory(("read", "xy", "AB"), ("move", "c", "CE"))
        names = {"reader"}
        routes = [dict(r, planned=["reader"]) for r in map_sites(head[0], {"reader": {v: [0, 1, 2] for v in VERSIONS}})]
        ledger = [dict(r, credit=None, observations={"reader": dict(status="survived")}) for r in routes]
        with TemporaryDirectory() as work, patch("compiler_witness_review.load_inventory", return_value=self.base):
            root = Path(work)
            pinned(root / "current-plan.json", self.base[0])
            rows = [dict(row, method=site["method"], operation=site["operation"], slot=i)
                    for i, (row, site) in enumerate(zip(self.before, self.base[0]["sites"], strict=True))]
            _, self.campaign["results"] = pinned(root / "profile-results.json", rows)
            spec = (root, "jar", *pinned(root / "survivors.json", self.campaign))
            lead = pinned(root / "comparison.json", self.comparison("reader"))
            summary = {}
            prior = histories([spec], None, [lead, lead], summary)
            result = review(head, prior, (names, routes), ledger)
            self.assertEqual(summary[self.campaign["plan"]]["distinct"], 2)
            self.assertEqual(result["tracked"], 2)
            self.assertEqual(result["comparisons"], {"survived": 2})
            self.assertEqual([r["head"] for r in result["outstanding"]], ["x", "y"])
            self.assertNotIn("score", result)
            with self.assertRaisesRegex(ValueError, "matching --history"):
                list(histories([], None, [lead], {}))
            lead[0].write_text("{}")
            with self.assertRaisesRegex(ValueError, "pin"):
                list(histories([spec], None, [lead], {}))
