from copy import deepcopy
import unittest

from compiler_profile_grade import current, witness
from compiler_profile_inputs import PROFILES
from compiler_profile_routes import route
from test_compiler_profile_routes import population
from compiler_mutation.plan import VERSIONS


JVM = sorted(set(PROFILES) - {"js"})


def value(profile="selectors", response=None):
    before = PROFILES[profile][-1]
    return dict(status="value_change", witnesses=dict(application=[before, response or before.replace("left", "right")]))


def report():
    return dict(status="diagnostic_change", witnesses={"REPORT.enums": [[], ["10:36 ordinal"]]})


def run(count, hits, profiles=JVM):
    plan = population([f"{i:04d}" for i in range(count)])
    reach = {name: {v: list(range(count)) for v in VERSIONS} for name in profiles}
    previous = {i: "killed" for i in plan["selected"]}
    table = route(plan, reach, previous, profiles, shards=1, hybrid=2)
    for row in table:
        row["planned"] = ["selectors", "enums"]
    results = {}
    for i, row in enumerate(table):
        results[row["id"]] = ({"selectors": value()} if i < hits else
                              {"selectors": {"status": "survived"}, "enums": {"status": "survived"}})
    return plan, table, results, profiles


class CurrentScoreTest(unittest.TestCase):
    def test_exact_threshold_uses_current_bodies_once_and_never_credits_the_archive(self):
        plan, rows, results, profiles = run(20, 16)
        initial = current(plan, rows, results, profiles)
        self.assertTrue(initial["passed"])
        self.assertFalse(initial["target_met"])
        results["0016"]["enums"] = report()
        grade = current(plan, rows, results, profiles)
        self.assertEqual((grade["denominator"], grade["minimum"], grade["target"], grade["killed"]), (20, 8, 17, 17))
        self.assertEqual(grade["credits"], {"application": 16, "REPORT.enums": 1})
        self.assertEqual(grade["skipped_after_proof"], 16)
        self.assertTrue(grade["passed"])
        self.assertTrue(grade["target_met"])

    def test_report_change_reaches_the_minimum_without_reaching_the_target(self):
        plan, rows, results, profiles = run(20, 7)
        self.assertFalse(current(plan, rows, results, profiles)["passed"])
        results["0007"]["enums"] = report()
        grade = current(plan, rows, results, profiles)
        self.assertEqual((grade["denominator"], grade["minimum"], grade["killed"]), (20, 8, 8))
        self.assertEqual(grade["credits"], {"application": 7, "REPORT.enums": 1})
        self.assertEqual(grade["skipped_after_proof"], 7)
        self.assertTrue(grade["passed"])
        self.assertEqual((grade["target"], grade["more_to_target"], grade["target_met"]), (17, 9, False))
        self.assertTrue(current(*run(20, 17))["target_met"])
        # Both percentages round up when displayed. Use exact counts for each decision.
        self.assertFalse(current(*run(101, 40))["passed"])
        self.assertFalse(current(*run(119, 101))["target_met"])
        pilot = current(*run(20, 20), pilot=True)
        self.assertFalse(pilot["passed"] or pilot["target_met"])

    def test_minimum_and_target_use_exact_counts_even_when_percentages_round_up(self):
        for size, killed, passed, target in (
            (20, 7, False, False), (20, 8, True, False), (20, 17, True, True),
            (98, 39, False, False), (98, 40, True, False),
            (119, 101, True, False), (119, 102, True, True),
        ):
            with self.subTest(size=size, killed=killed):
                grade = current(*run(size, killed))
                self.assertEqual((grade["passed"], grade["target_met"]), (passed, target))
                self.assertEqual(grade["more_needed"], max(0, grade["minimum"] - killed))
                self.assertEqual(grade["more_to_target"], max(0, grade["target"] - killed))

    def test_unreached_and_deferred_sites_remain_in_the_denominator(self):
        plan, rows, results, profiles = run(20, 19)
        tail = rows[-1]
        tail.update(planned=[], shard=None)
        results[tail["id"]] = {}
        grade = current(plan, rows, results, profiles)
        self.assertFalse(grade["eligible"])
        self.assertFalse(grade["passed"])
        self.assertEqual((grade["denominator"], grade["deferred"]), (20, 1))
        tail.update(paired=[], profiles={v: [] for v in VERSIONS})
        grade = current(plan, rows, results, profiles)
        self.assertTrue(grade["eligible"])
        self.assertEqual((grade["uncovered"], grade["denominator"]), (1, 20))

    def test_remaining_evidence_ceiling_keeps_negative_and_uncovered_rows(self):
        plan, rows, results, profiles = run(6, 2)
        # One uncovered candidate, two exhausted and one with another available profile.
        for row in rows[2:4]:
            row.update(paired=["selectors", "enums"], profiles={v: ["selectors", "enums"] for v in VERSIONS})
        rows[-1].update(planned=[], paired=[], profiles={v: [] for v in VERSIONS}, shard=None)
        results[rows[-1]["id"]] = {}
        grade = current(plan, rows, results, profiles)
        self.assertEqual((grade["killed"], grade["uncovered"], grade["exhausted"]), (2, 1, 2))
        self.assertEqual(grade["possible_with_remaining_inputs"], 3)
        self.assertEqual(grade["more_needed"], grade["minimum"] - 2)
        self.assertFalse(grade["passed"])

    def test_source_gaps_separate_no_pair_from_spent_and_unresolved_inputs(self):
        plan, rows, results, profiles = run(9, 2)
        left, right = VERSIONS
        inputs = ({left: [], right: []}, {left: ["enums"], right: []},
                  {left: ["enums"], right: ["selectors"]})
        for row, coverage in zip(rows[2:5], inputs, strict=True):
            row.update(profiles=coverage, paired=[], planned=[])
            results[row["id"]] = {}
        # The target-specific method has two source locations but costs exactly one body.
        plan["sites"][4]["targets"][right] = dict(path="Other.kt", line=10)
        rows[4]["source"] = ["Other.kt:10", "Source.kt:5"]
        for row in rows[5:7]:
            row.update(profiles={v: ["selectors", "enums"] for v in VERSIONS}, paired=["selectors", "enums"])
        results["0005"]["enums"]["status"] = "compiler_error"
        for trial in results["0006"].values():
            trial["status"] = "timed_out"
        rows[7].update(planned=[])
        results["0007"] = {}
        grade = current(plan, rows, results, profiles, pilot=True)
        self.assertEqual(grade["availability"], dict(credited=2, no_hits=1, one_version=1, disjoint=1,
                                                     exhausted=1, blocked=1, deferred=1, untried=1))
        self.assertEqual(grade["blocking"], {"timed_out": 2})
        self.assertEqual(grade["closed_by_source"], {
            "Source.kt": dict(no_hits=1, one_version=1, exhausted=1),
            "Other.kt, Source.kt": dict(disjoint=1),
        })
        self.assertEqual((grade["minimum"], grade["target"], grade["possible_with_remaining_inputs"]), (4, 8, 5))
        self.assertEqual(grade["minimum_sites_needing_new_inputs"], 0)
        self.assertEqual(grade["target_sites_needing_new_inputs"], 3)
        self.assertEqual((grade["more_needed"], grade["more_to_target"]), (2, 6))
        self.assertFalse(grade["passed"])

    def test_bounds_reject_ambiguous_evidence_even_when_the_intersection_looks_valid(self):
        plan, rows, results, profiles = run(2, 1, ["selectors", "enums"])
        for field in ("duplicate", "unknown", "extra", "missing", "duplicate_pair", "source", "method", "operation"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                copy = deepcopy(rows)
                row = copy[0]
                if field in {"duplicate", "unknown"}:
                    row["profiles"][VERSIONS[0]].append("selectors" if field == "duplicate" else "hidden")
                elif field == "extra":
                    row["profiles"]["2.1.0"] = list(row["paired"])
                elif field == "missing":
                    row["profiles"].pop(VERSIONS[-1])
                elif field == "duplicate_pair":
                    row["paired"].append("enums")
                elif field == "source":
                    row["source"] = ["Other.kt:1"]
                else:
                    row[field] = "unrelated"
                current(plan, copy, results, profiles)

    def test_blocked_inputs_can_still_reach_the_threshold_on_replay(self):
        for failure in ("timed_out", "harness_error", "unstable"):
            for paired in (["selectors"], ["selectors", "enums"]):
                with self.subTest(failure=failure, paired=paired):
                    plan, rows, results, profiles = run(20, 16)
                    for row in rows[16:19]:
                        row.update(planned=[], paired=[], profiles={v: [] for v in VERSIONS}, shard=None)
                        results[row["id"]] = {}
                    last = rows[-1]
                    last.update(planned=paired, paired=paired, profiles={v: paired for v in VERSIONS})
                    results[last["id"]] = {p: {"status": "survived"} for p in paired}
                    results[last["id"]]["selectors"] = {"status": failure}
                    grade = current(plan, rows, results, profiles)
                    self.assertFalse(grade["passed"])
                    self.assertEqual(grade["blocking"], {failure: 1})
                    self.assertEqual((grade["denominator"], grade["killed"], grade["uncovered"]), (20, 16, 3))
                    self.assertEqual((grade["exhausted"], grade["possible_with_remaining_inputs"]), (0, 17))

    def test_a_pilot_or_missing_profile_cannot_pass_even_at_one_hundred_percent(self):
        for grade in (current(*run(2, 2, ["selectors", "enums"])), current(*run(2, 2), pilot=True)):
            self.assertFalse(grade["passed"])
            self.assertFalse(grade["target_met"])
        plan, rows, results, profiles = run(2, 2)
        plan["population"] = "pilot"
        with self.assertRaises(ValueError):
            current(plan, rows, results, profiles)

    def test_missing_extra_or_duplicate_rows_and_attempts_are_invalid(self):
        plan, rows, results, profiles = run(2, 1)
        for plan2, rows2, results2 in (
            (plan, rows[:1], results), (plan, [rows[0], rows[0]], results),
            (dict(plan, sites=plan["sites"] * 2), rows, results), (plan, rows, dict(results, extra={})),
            (plan, rows, dict(results, **{"0001": {"selectors": {"status": "survived"}}})),
            (plan, rows, dict(results, **{"0000": {"selectors": value(), "enums": report()}})),
            (plan, rows, dict(results, **{"0000": {"enums": report()}})),
            (plan, rows, dict(results, **{"0000": {"selectors": {"status": "killed"}}})),
        ):
            with self.assertRaises(ValueError):
                current(plan2, rows2, results2, profiles)
        for wrong in (["enums", "enums"], ["selectors", "not-a-profile"]):
            clone = deepcopy(rows)
            clone[0]["planned"] = wrong
            with self.assertRaises(ValueError):
                current(plan, clone, results, profiles)

    def test_an_infrastructure_error_remains_red_even_with_an_independent_positive(self):
        for failure in ("timed_out", "harness_error", "unstable"):
            plan, rows, results, profiles = run(20, 19)
            results["0019"] = {"selectors": {"status": failure}, "enums": report()}
            grade = current(plan, rows, results, profiles)
            self.assertFalse(grade["passed"])
            self.assertFalse(grade["target_met"])
            self.assertIn(failure, grade["blocking"])
            self.assertEqual(grade["availability"], {"credited": 20})
            self.assertEqual(grade["minimum_sites_needing_new_inputs"], 0)

    def test_boxed_numbers_credit_successful_widening_but_never_an_exception(self):
        original = PROFILES["definite"][-1]
        self.assertTrue(original.endswith("|rejected"))
        for token, expected in (("4", "application"), ("IllegalArgumentException", None)):
            changed = original.removesuffix("rejected") + token
            self.assertEqual(witness("definite", value("definite", changed)), expected)
        self.assertIsNone(witness("definite", dict(status="application_error")))

    def test_an_extra_constructor_warning_needs_an_independent_nonexceptional_run(self):
        broken = value("creation-full", "binary.creation|rejected|rejected|mixed|rejected")
        broken["witnesses"]["REPORT.fallback"] = [[], ["17:46 createInstance"]]
        self.assertIsNone(witness("creation-full", broken))
        warning = dict(status="diagnostic_change", witnesses={"REPORT.fallback": [[], ["13:48 createInstance"]]})
        self.assertEqual(witness("rejections", warning), "REPORT.fallback")
        accepted = value("rejections", "binary.rejections|rejected|rejected|rejected|wrong|[]")
        self.assertEqual(witness("rejections", accepted), "application")
        effects = value("rejections", PROFILES["rejections"][-1].replace("[]", "[initialize, default, constructed-19]"))
        self.assertEqual(witness("rejections", effects), "application")

    def test_changed_abstract_flags_need_the_same_constructor_outcomes(self):
        expected = PROFILES["abstract"][-1]
        wrong_flag = expected.replace("abstract, sealed", "abstract data, sealed")
        self.assertNotEqual(wrong_flag, expected)
        self.assertEqual(witness("abstract", value("abstract", wrong_flag)), "application")
        wrong_outcome = wrong_flag.replace("required", "abstract")
        self.assertIsNone(witness("abstract", value("abstract", wrong_outcome)))

    def test_traces_exceptions_disagreements_and_failures_are_not_evidence(self):
        from compiler_profile_diagnostics import WIRE
        trace = dict(status="diagnostic_change", witnesses={"REPORT.encodedNames": [WIRE, []]})
        self.assertIsNone(witness("diagnostics", trace))
        for status in ("compiler_error", "application_error", "report_error", "version_disagreement", "survived"):
            self.assertIsNone(witness("selectors", {"status": status}))
        for name, old, new in (("java-owners", "|0", "|rejected"), ("creation", "default", "rejected"),
                               ("abstract", "denied", "abstract"),
                               ("selectors", "left", "ERROR [java.lang.IllegalArgumentException]")):
            after = PROFILES[name][-1].replace(old, new)
            self.assertIsNone(witness(name, value(name, after)), name)
        valid = value("selectors", PROFILES["selectors"][-1].replace("no match", "right"))
        self.assertEqual(witness("selectors", valid), "application")

    def test_unchecked_outputs_and_falsified_baselines_are_not_evidence(self):
        for key, pair in (("application", ["wrong", "after"]),
                          ("application", [PROFILES["selectors"][-1], PROFILES["selectors"][-1]]),
                          ("application", [PROFILES["selectors"][-1], "wrong|1|2|3|4"]),
                          ("REPORT.custom", [[], ["unsupported"]]), ("REPORT.enums", [[], ["unsupported"]])):
            with self.assertRaises(ValueError):
                witness("selectors", dict(status="value_change", witnesses={key: pair}))
        with self.assertRaises(ValueError):
            witness("enums", dict(status="diagnostic_change", witnesses={"REPORT.enums": [[], False]}))


if __name__ == "__main__":
    unittest.main()
