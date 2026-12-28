from copy import deepcopy
import unittest

from compiler_followup import controls, rank
from compiler_mutation.plan import VERSIONS
from compiler_profile_inputs import PROFILES
from test_compiler_profile_grade import run, value


INPUTS = ["selectors", "enums", "foreign", "hidden"]


def fixture(n, profiles=INPUTS):
    plan, rows, results, _ = run(n, 0, profiles)
    for row in rows:
        row.update(observations=results[row["id"]], credit=None)
    return plan, rows


def hit(row, name):
    changed = PROFILES[name][-1].partition("|")[0] + "|"
    changed += "|".join(["different"] * PROFILES[name][-1].count("|"))
    row.update(planned=[name], observations={name: value(name, changed)},
               credit=dict(profile=name, witness="application"))


class FollowupTest(unittest.TestCase):
    def test_pays_for_all_controls_and_repeats_once_per_profile(self):
        plan, rows = fixture(3)
        before = deepcopy(rows)
        report = rank(plan, rows, INPUTS, 16)
        self.assertEqual(rows, before)
        self.assertEqual(report["reasons"], {"scheduled": 2, "budget": 1})
        self.assertEqual((report["control_calls"], report["marked_calls"], report["maximum_calls"]), (8, 4, 16))
        self.assertEqual(report["groups"], [["--profiles", "foreign", "--hybrid", "1", "--shards", "1",
                                              "--pilot-sites", "0000", "0001"]])
        self.assertNotIn("score", report)
        self.assertEqual(rank(plan, rows, INPUTS, 11)["groups"], [])
        self.assertEqual(controls("partitions"), 10)  # external caller
        self.assertEqual(controls("suite"), 10)
        self.assertEqual(controls("inherited"), 12)  # external dependency and Full fallback
        self.assertEqual(controls("hidden"), 18)  # two source rounds plus fallback
        for bad in (False, 0, -1, 0.1):
            with self.assertRaises(ValueError):
                rank(plan, rows, INPUTS, bad)

    def test_method_witness_beats_file_hint_but_never_turns_into_a_credit(self):
        plan, rows = fixture(3)
        hit(rows[0], "hidden")
        hit(rows[1], "foreign")
        plan["sites"][1]["descriptor"] = "(I)V"
        report = rank(plan, rows, INPUTS, 26)
        self.assertEqual(report["reasons"], {"credited": 2, "scheduled": 1})
        self.assertEqual(report["groups"][0][1], "hidden")
        self.assertEqual(report["decisions"][-1]["method"], [1, 1, 0])
        self.assertEqual(report["maximum_calls"], 26)
        self.assertEqual(rank(plan, rows, INPUTS, 25)["groups"][0][1], "foreign")

    def test_additional_coverage_selects_an_untried_input_without_double_counting(self):
        plan, rows = fixture(2)
        rows[0].update(planned=[], observations={}, paired=["hidden"], profiles={v: ["hidden"] for v in VERSIONS})
        report = rank(plan, rows, INPUTS, 32)
        self.assertEqual(report["groups"][0][1], "hidden")
        self.assertEqual(report["decisions"][1]["method"], [0, 0, 1])
        self.assertEqual(report["reasons"], {"deferred": 1, "scheduled": 1})

    def test_paid_controls_are_reused_when_comparing_marginal_costs(self):
        profiles = ["selectors", "enums", "dispatch", "foreign"]
        plan, rows = fixture(8, profiles)
        for i in range(4):
            hit(rows[i], "dispatch")
        hit(rows[4], "foreign")
        hit(rows[5], "foreign")
        for i in (3, 4, 5, 7):
            plan["sites"][i]["descriptor"] = "(I)V"
        # Dispatch has 3 wins for the first overload and 1 for the second. Foreign has 2
        # for the second. After paying dispatch controls, reusing them costs 4 instead of 12.
        report = rank(plan, rows, profiles, 24)
        self.assertEqual(report["reasons"], {"credited": 6, "scheduled": 2})
        self.assertEqual(report["groups"][0][1], "dispatch")
        self.assertEqual(report["groups"][0][-2:], ["0006", "0007"])
        self.assertEqual(report["maximum_calls"], 16)

    def test_one_sided_coverage_and_no_clean_survivors_are_not_scheduled(self):
        plan, rows = fixture(6)
        both = ["selectors", "enums"]
        rows[0].update(paired=both, profiles={VERSIONS[0]: INPUTS, VERSIONS[1]: both})
        rows[1].update(planned=[], observations={}, paired=[], profiles={v: [] for v in VERSIONS})
        rows[2]["observations"]["selectors"] = dict(status="timed_out")
        rows[3]["observations"]["selectors"] = dict(status="compiler_error")
        rows[3]["observations"]["enums"] = dict(status="application_error")
        rows[4]["observations"]["enums"] = dict(status="version_disagreement")
        rows[5]["observations"]["selectors"] = dict(status="report_error")
        report = rank(plan, rows, INPUTS, 100)
        self.assertEqual(report["blocking"], {"timed_out": 1})
        self.assertEqual(report["reasons"], dict(exhausted=1, uncovered=1, blocked=1, errors_only=1, scheduled=2))
        self.assertEqual(report["denominator"], 6)
        self.assertEqual(report["groups"][0][-2:], ["0004", "0005"])

    def test_stale_id_missing_trial_unsupported_credit_or_extra_observation_fails(self):
        for mutation in (
            lambda row: row.update(id="0001"),
            lambda row: row["observations"].pop("enums"),
            lambda row: row.update(credit=dict(profile="selectors", witness="application")),
            lambda row: row["observations"].update(hidden={"status": "survived"}),
            lambda row: row["observations"].update(enums={"status": "unknown"}),
            lambda row: row["profiles"][VERSIONS[1]].remove("foreign"),
        ):
            plan, rows = fixture(2)
            mutation(rows[0])
            with self.assertRaises(ValueError):
                rank(plan, rows, INPUTS, 100)
