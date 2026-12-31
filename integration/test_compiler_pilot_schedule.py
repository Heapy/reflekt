from copy import deepcopy
import unittest

from compiler_mutation.plan import VERSIONS
from compiler_observability import map_sites
from compiler_pilot_deltas import fixture_signatures
from compiler_pilot_schedule import Run, preview
from compiler_profile_grade import availability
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
        rows = [dict(row, slot=i, observations={}, credit=None, availability=availability(row, {}, None))
                for i, row in enumerate(map_sites(self.plan, hits))]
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

    def test_reopen_exhausted_sites_with_edited_or_newly_paired_inputs_only_once(self):
        gap = self.full.rows[2]
        gap["observations"] = {p: dict(status="survived") for p in gap["paired"]}
        gap["availability"] = "exhausted"
        self.full.signatures["foreign"] = "previous"
        changed, added = self.run_for("foreign"), self.run_for("enums")
        self.assertEqual(preview(self.full, [])["reopened"], [])
        result = preview(self.full, [changed, added, added])
        self.assertEqual(result["counts"]["reopened_sites"], 1)
        self.assertEqual(result["counts"]["reopened_pairs"], 2)
        row, = result["reopened"]
        self.assertEqual((row["slot"], row["previous"], row["source"]), (2, "exhausted", gap["source"]))
        self.assertEqual((row["newly_paired"], row["edited"], row["scheduled"]), (["enums"], ["foreign"], ["enums"]))
        changed.rows[2]["observations"]["foreign"] = dict(status="compiler_error")
        self.assertEqual(preview(self.full, [changed, added])["reopened"][0]["edited"], [])
        trial(added.rows[2], "enums")
        self.assertEqual(preview(self.full, [added])["reopened"], [])

    def test_only_new_paired_coverage_reopens_a_one_version_site(self):
        base = self.run_for("foreign", miss=("foreign", VERSIONS[0], 2))
        one_side = self.run_for("enums", miss=("enums", VERSIONS[1], 2))
        self.assertEqual(preview(base, [one_side])["reopened"], [])
        result = preview(base, [self.run_for("foreign")])
        row, = result["reopened"]
        self.assertEqual((row["slot"], row["previous"], row["newly_paired"]), (2, "one_version", ["foreign"]))
        self.assertEqual(row["edited"], [])

    def test_disjoint_or_unreached_sites_keep_the_archived_reason_and_ignore_still_untried_pairs(self):
        hits = {"foreign": {VERSIONS[0]: [0], VERSIONS[1]: [2]},
                "suite": {VERSIONS[0]: [2], VERSIONS[1]: [0]}}
        base = self.run_for("foreign", "suite")
        for item, coverage in zip(base.rows, map_sites(self.plan, hits), strict=True):
            item.update(coverage, availability=availability(coverage, {}, None))
        update = self.run_for("enums")
        result = preview(base, [update])
        self.assertEqual([(r["id"], r["previous"]) for r in result["reopened"]],
                         [("a", "disjoint"), ("b", "no_hits"), ("c", "disjoint")])
        open_case = self.run_for("foreign", "suite")
        open_case.rows[0].update(availability="untried", observations={"foreign": dict(status="survived")})
        self.assertEqual(preview(open_case, [update])["reopened"], [])

    def test_only_scheduled_pairs_without_current_trials_are_candidates(self):
        extra = self.run_for("enums")
        result = preview(self.full, [extra, extra])
        self.assertEqual(result["counts"]["candidate_sites"], 1)
        self.assertEqual(result["counts"]["candidate_pairs"], 2)
        self.assertEqual(result["candidate_reasons"], {"new_pair": 1, "first_trial": 1})
        self.assertEqual(set(result["candidates"]), {"enums", "suite"})
        first, = result["candidates"]["suite"]
        added, = result["candidates"]["enums"]
        self.assertEqual((added["slot"], added["id"], added["reason"]), (2, "c", "new_pair"))
        self.assertEqual(first, dict(added, reason="first_trial"))
        self.assertIsNone(first["previous"])
        self.full.rows[2]["observations"]["suite"] = dict(status="survived")
        extra.rows[2]["observations"]["enums"] = dict(status="timed_out")
        attempted = preview(self.full, [extra])
        self.assertEqual(attempted["candidates"], {})
        self.assertEqual(attempted["counts"]["scheduled_blockers"], 1)

    def test_edited_retry_needs_fresh_controls_and_preserves_the_archived_failure(self):
        self.full.signatures.update(foreign="changed", suite="stale")
        self.full.rows[2].update(availability="exhausted", observations={
            "foreign": dict(status="application_error"), "suite": dict(status="survived")})
        self.assertEqual(preview(self.full, [])["candidates"], {})
        updated = self.run_for("foreign")
        result = preview(self.full, [updated])
        self.assertEqual(result["candidate_reasons"], {"edited_retry": 1})
        retry, = result["candidates"]["foreign"]
        self.assertEqual((retry["id"], retry["previous"]), ("c", "application_error"))
        self.assertEqual(result["pending_repeats"], {"foreign": ["a", "b"]})
        self.assertEqual(result["reopened"][0]["scheduled"], ["foreign"])
        trial(updated.rows[2], "foreign")
        detected = preview(self.full, [updated])
        self.assertEqual(detected["candidates"], {})
        self.assertEqual(detected["counts"]["pilot_leads"], 1)

    def test_one_sided_control_or_any_confirmed_lead_removes_the_candidate(self):
        extra = self.run_for("enums", miss=("enums", VERSIONS[0], 2))
        available = preview(self.full, [extra])
        self.assertNotIn("enums", available["candidates"])
        trial(self.full.rows[2], "suite")
        self.assertEqual(preview(self.full, [extra])["candidates"], {})
        # A confirmed pilot outside the budget still belongs to the routing review.
        skipped = self.run_for("foreign")
        trial(skipped.rows[2], "foreign")
        result = preview(self.run_for("foreign", "suite"), [self.run_for("enums"), skipped])
        self.assertEqual(result["counts"]["unscheduled_leads"], 1)
        self.assertEqual(result["counts"]["candidate_sites"], 2)
        self.assertTrue(all(r["id"] != "c" for trials in result["candidates"].values() for r in trials))

    def test_keep_each_blocking_trial_even_without_a_previous_or_current_witness(self):
        extra = self.run_for("enums")
        # The planner picks enums and suite ahead of foreign.
        skipped = self.run_for("foreign")
        for index, status in enumerate(("harness_error", "timed_out", "unstable")):
            skipped.rows[index]["observations"]["foreign"] = dict(
                status=status, versions={v: dict(status=status, reason="test") for v in VERSIONS})
        extra.rows[0]["observations"]["enums"] = dict(status="compiler_error")
        extra.rows[2]["observations"]["enums"] = dict(status="timed_out")
        result = preview(self.full, [extra, skipped, skipped])
        self.assertEqual(result["counts"]["pilot_leads"], 0)
        self.assertEqual(result["pilot_outcomes"], dict(harness_error=2, unstable=2, timed_out=3, compiler_error=1))
        self.assertEqual(result["counts"]["blocking_pilot_trials"], 7)
        self.assertEqual(result["counts"]["scheduled_blockers"], 1)
        first, *rest = result["blocking_trials"]
        self.assertEqual(first, dict(evidence_index=1, id="c", profile="enums", scheduled=True,
                                     trial=dict(status="timed_out")))
        self.assertEqual([b["evidence_index"] for b in rest], [2, 2, 2, 3, 3, 3])
        self.assertFalse(any(b["scheduled"] for b in rest))
        self.assertEqual(rest[0]["trial"], skipped.rows[0]["observations"]["foreign"])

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
