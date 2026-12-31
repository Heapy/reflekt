from copy import deepcopy
import unittest

from compiler_mutation.plan import VERSIONS
from compiler_observability import map_sites
from compiler_pilot_deltas import fixture_signatures
from compiler_pilot_schedule import Run, preview
from test_compiler_profile_routes import population
from test_compiler_route_review import trial


class SchedulePreviewTest(unittest.TestCase):
    def setUp(self):
        self.plan = population("abc")
        for site in self.plan["sites"]:
            site["method"] = "enumOperation"
            for target in site["targets"].values():
                target["path"] = "ReflectionRecognizer.kt"
        self.full = self.run_for("foreign", "suite")
        for row in self.full.rows[:2]:
            trial(row, "foreign")

    def run_for(self, *names, miss=None):
        hits = {name: {v: [0, 1, 2] for v in VERSIONS} for name in names}
        if miss:
            name, version, slot = miss
            hits[name][version].remove(slot)
        rows = [dict(row, slot=i, observations={}, credit=None) for i, row in enumerate(map_sites(self.plan, hits))]
        return Run(deepcopy(self.plan), fixture_signatures(names), rows, dict(hybrid=2, shards=1))

    def test_selects_with_the_real_planner_before_consulting_any_witnesses(self):
        extra = self.run_for("enums", miss=("enums", VERSIONS[-1], 1))
        trial(extra.rows[2], "enums")
        before = preview(self.full, [extra])
        self.assertEqual(before["denominator"], 3)
        self.assertNotIn("score", before)
        risk, = before["at_risk"]
        self.assertEqual((risk["id"], risk["planned"], risk["alternatives"]), ("a", ["enums", "suite"], []))
        self.assertEqual(before["counts"]["without_alternative"], 1)
        trial(extra.rows[0], "enums")
        after = preview(self.full, [extra, extra])
        self.assertEqual(after["at_risk"], [dict(risk, alternatives=["enums"])])
        self.assertEqual(after["counts"]["without_alternative"], 0)
        self.assertEqual(after["counts"]["pilot_leads"], 1)
        self.assertEqual(after["pilot_leads"][0]["id"], "c")

    def test_replace_misses_and_separate_a_failed_repeat_from_selection(self):
        replacement = self.run_for("foreign", miss=("foreign", VERSIONS[0], 0))
        replacement.rows[1]["observations"]["foreign"] = dict(status="application_error")
        result = preview(self.full, [replacement])
        self.assertEqual(result["counts"]["displaced"], 1)
        self.assertEqual(result["counts"]["unconfirmed"], 1)
        first, second = result["at_risk"]
        self.assertFalse(first["paired"])
        self.assertTrue(second["scheduled"])
        self.assertEqual(second["repeat"], ["application_error"])
        self.assertEqual(result["refreshed"], ["foreign"])
        self.assertEqual(result["frozen"], ["suite"])

    def test_conflicting_controls_cannot_be_combined_to_invent_a_pair(self):
        inputs = [self.run_for("enums", miss=("enums", v, 1)) for v in VERSIONS]
        with self.assertRaisesRegex(ValueError, "Conflicting"):
            preview(self.full, inputs)

    def test_conflicting_values_or_noncredit_changes_cannot_cover_a_displaced_witness(self):
        first = self.run_for("enums")
        trial(first.rows[0], "enums")
        trial(first.rows[1], "enums", credited=False)
        second = deepcopy(first)
        second.rows[0]["observations"]["enums"]["witnesses"]["application"][-1] = "test|different"
        result = preview(self.full, [first, second])
        self.assertEqual(result["counts"]["conflicting_repeats"], 1)
        self.assertEqual(result["counts"]["without_alternative"], 2)

    def test_frozen_edits_and_missing_controls_are_explicit(self):
        self.full.signatures.update(foreign="old", suite="old")
        updated = self.run_for("foreign")
        updated.plan["execution"] = {"host": "another"}
        updated.plan["classpath"] = {"adapter": "optional"}
        result = preview(self.full, [updated])
        self.assertEqual(result["stale_frozen"], ["suite"])
        self.assertEqual(result["pending_repeats"], {"foreign": ["a", "b"]})
        trial(updated.rows[0], "foreign")
        repeated = preview(self.full, [updated])
        self.assertEqual(repeated["pending_repeats"], {"foreign": ["b"]})
        self.assertEqual(repeated["counts"]["changed_without_retry"], 1)
        self.assertIn("enums", result["missing"])
        self.assertNotIn("js", result["missing"])
        updated.plan["compiler"] = "different"
        with self.assertRaisesRegex(ValueError, "inventory"):
            preview(self.full, [updated])

    def test_reject_partial_rows_and_missing_input_coverage(self):
        extra = self.run_for("enums")
        with self.assertRaisesRegex(ValueError, "ledger"):
            preview(self.full, [extra._replace(rows=extra.rows[:-1])])
        extra.signatures["actions"] = "missing"
        with self.assertRaisesRegex(ValueError, "coverage"):
            preview(self.full, [extra])
