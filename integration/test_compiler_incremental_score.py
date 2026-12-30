import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_control_review import load_dispatch, verify
from compiler_incremental_score import VERSIONS, bounded_followups, measured_profiles, report
from compiler_mutation.plan import digest
from compiler_observability import map_sites, source_locations
from compiler_witness_review import review


def inventory(*methods):
    sites, hashes = [], {}
    for name, ids, body in methods:
        for i, v in enumerate(VERSIONS):
            hashes[("Owner", name, "()Z"), v] = body[i]
        for offset, key in enumerate(ids):
            targets = {v: dict(instruction=offset, path="Owner.kt", line=3) for v in VERSIONS}
            sites.append(dict(id=key, owner="Owner", method=name, descriptor="()Z", scope="body",
                              operation="boolean-return", opcode=172, targets=targets))
    ids = sorted(s["id"] for s in sites)
    return dict(population="full", versions=list(VERSIONS), selected=ids, sites=sites), hashes


def trial(key, status=None, credit=False, profile="reader", *, reached=None):
    result = dict(status=status)
    if credit:
        result["witnesses"] = {"application": ["receipt|ok", "receipt|wrong"]}
    if reached is None:
        reached = VERSIONS if status else ()
    return dict(id=key, control=profile, paired=[profile] if set(reached) == set(VERSIONS) else [],
                profiles={v: [profile] if v in reached else [] for v in VERSIONS},
                observations={profile: result} if status else {},
                credit=dict(profile=profile, witness="application") if credit else None)


def inspect(base, head, before=(), after=(), **options):
    def ledgers(inventory, samples):
        sites = {s["id"]: s for s in inventory[0]["sites"]}
        for rows in samples:
            data = []
            for row in rows:
                site = sites[row["id"]]
                data.append(dict(row, source=source_locations(site), method=site["method"], operation=site["operation"]))
            yield {r["control"] for r in rows}, data

    return report(base, head, ledgers(base, before), ledgers(head, after), **options)


class WitnessHistoryTest(unittest.TestCase):
    def setUp(self):
        self.head = inventory(("read", "a", "AB"), ("move", "bcde", "CD"), ("target", "f", "EF"))
        first = inventory(("read", "r", "AB"), ("move", "stuv", "CD"), ("target", "w", "EZ"))
        second = inventory(("read", "a", "AB"), ("move", "lmno", "CD"), ("target", "p", "XF"))
        self.sources = [
            (first, [dict(id=key, witnesses={"reader"}) for key in "rstuvw"], "first"),
            (second, [dict(id=key, witnesses={"other"}) for key in "alop"], "second"),
        ]
        reach = {"reader": {v: [0, 1, 2, 4, 5] for v in VERSIONS}, "other": {v: [0, 1, 2, 3, 5] for v in VERSIONS}}
        reach["reader"][VERSIONS[-1]].append(3)
        self.routes = [dict(row, planned=["reader" if row["id"] == "e" else "other"])
                       for row in map_sites(self.head[0], reach)]
        self.dispatch = set(reach), self.routes

    def test_schedule_unions_detectors_by_method_on_both_versions_without_credit(self):
        result = review(self.head, self.sources, self.dispatch)
        self.assertEqual(result, review(self.head, reversed(self.sources), self.dispatch))
        self.assertEqual((result["denominator"], result["tracked"]), (6, 5))
        self.assertEqual(result["schedule"]["counts"], {"scheduled": 3, "omitted": 1, "unavailable": 1})
        self.assertEqual([row["head"] for row in result["schedule"]["missing"]], ["c", "d"])
        self.assertNotIn("comparisons", result)
        self.assertNotIn("score", result)
        with self.assertRaisesRegex(ValueError, "one combined replay"):
            review(self.head, self.sources * 2, self.dispatch)
        with self.assertRaisesRegex(ValueError, "inventory"):
            review(self.head, self.sources, (self.dispatch[0], self.routes[:-1]))

    def test_candidate_uses_the_frozen_budget_without_changing_merged_outcomes(self):
        head = inventory(("read", "abcde", "AB"))
        base = inventory(("read", "rstuv", "AB"))
        names = ["scope", "abstract"]
        history = [(base, [dict(id="r", witnesses={"scope"}), dict(id="s", witnesses={"abstract"}),
                           dict(id="t", witnesses=set(names))], "earlier")]
        coverage = {name: {v: list(range(5)) for v in VERSIONS} for name in names}
        coverage["scope"][VERSIONS[-1]].remove(2)
        coverage["abstract"][VERSIONS[0]].remove(4)
        routes = [dict(row, slot=i, planned=["scope" if i == 4 else "abstract"])
                  for i, row in enumerate(map_sites(head[0], coverage))]
        dispatch = set(names), routes
        ledger = []
        for row in routes:
            sample = trial(row["id"], "value_change", True, row["planned"][0])
            ledger.append(dict(row, observations=sample["observations"], credit=sample["credit"]))
        frozen = review(head, history, dispatch, ledger)
        compared = review(head, history, dispatch, ledger, planner=(names, 1))
        routing = compared.pop("routing")
        self.assertEqual(frozen, compared)
        self.assertEqual(routing["changed"], {"different_inputs": 3})
        self.assertEqual([r["id"] for r in routing["restored"]], ["a"])
        self.assertEqual([r["id"] for r in routing["displaced"]], ["b"])
        self.assertEqual([r["id"] for r in routing["head_displaced"]], ["a", "b", "d"])
        self.assertEqual([r["planned"] for r in routes], [["abstract"]] * 4 + [["scope"]])
        controls = review(head, history, dispatch, planner=(names, 1))
        self.assertNotIn("head_displaced", controls["routing"])
        self.assertNotIn("comparisons", controls)
        with self.assertRaisesRegex(ValueError, "budget"):
            review(head, history, dispatch, planner=(names, 2))
        with self.assertRaisesRegex(ValueError, "profiles"):
            review(head, history, dispatch, planner=(names[:1], 1))
        with self.assertRaisesRegex(ValueError, "input order"):
            review(head, history, dispatch, planner=([*names, names[0]], 1))
        both = [dict(row, planned=[n for n in reversed(names) if n in row["paired"]]) for row in routes]
        ordered = review(head, history, (set(names), both), planner=(names, 2))["routing"]
        self.assertEqual(ordered, dict(hybrid=2, changed={"reordered": 3}, restored=[], displaced=[]))

    def test_full_replay_separates_alternatives_errors_and_untested_previous_inputs(self):
        ledger = []
        for route, status in zip(self.routes, ["value_change", "compiler_error", "value_change",
                                               "survived", "survived", "survived"]):
            profile, = route["planned"]
            sample = trial(route["id"], status, status == "value_change", profile)
            ledger.append(dict(route, observations=sample["observations"], credit=sample["credit"]))
        result = review(self.head, self.sources, self.dispatch, ledger)
        self.assertEqual(result["comparisons"], {"same_profile": 1, "different_profile": 1,
                                                "partial_repeat": 2, "not_retried": 1})
        self.assertEqual([r["head"] for r in result["outstanding"]], ["b", "d", "e"])
        first = result["outstanding"][0]
        self.assertEqual(first["trials"], {"other": ["compiler_error"]})
        self.assertEqual(first["untried"], ["reader"])
        self.assertEqual(len(first["base"]), 2)
        with self.assertRaisesRegex(ValueError, "inventory"):
            review(self.head, self.sources, self.dispatch, ledger[:-1])
        first_only = review(self.head, self.sources[:1], self.dispatch, ledger)
        self.assertEqual(first_only["comparisons"]["survived"], 1)
        ledger[4]["observations"]["reader"]["status"] = "report_error"
        error = review(self.head, self.sources[:1], self.dispatch, ledger)
        self.assertEqual(error["comparisons"]["unconfirmed"], 1)
        self.assertNotIn("survived", error["comparisons"])
        with self.assertRaisesRegex(ValueError, "schedule"):
            review(self.head, self.sources, self.dispatch, [dict(ledger[0], planned=[]), *ledger[1:]])


class IncrementalScoreTest(unittest.TestCase):
    def setUp(self):
        self.base = inventory(("read", "a", "AB"), ("removed", "b", "CD"))
        self.head = inventory(("read", "a", "AC"), ("added", "cd", "EF"))

    def test_schedule_matches_unchanged_positions_without_transferring_results(self):
        base = inventory(("read", "abc", "AB"))
        head = inventory(("read", "def", "AB"), ("extra", "g", "XY"))
        before = [[trial(key, "value_change", True) for key in "abc"]]
        # A second detector for the first site is sufficient to keep it on the schedule.
        before.append([trial("a", "value_change", True, profile="second"), trial("b"), trial("c")])
        reach = {"reader": {VERSIONS[0]: [0, 1, 2, 3], VERSIONS[1]: [0, 1, 3]},
                 "second": {v: [0, 1, 2, 3] for v in VERSIONS}}
        rows = [dict(row, planned=["second"]) for row in map_sites(head[0], reach)]
        result = inspect(base, head, before, dispatch=(set(reach), rows))
        self.assertEqual(result["schedule"]["counts"], {"scheduled": 1, "omitted": 1, "unavailable": 1})
        self.assertEqual(result["schedule"]["missing"], [
            dict(base="b", head="e", state="omitted", previous=["reader"], paired=["reader"], planned=["second"]),
            dict(base="c", head="f", state="unavailable", previous=["reader"], paired=[], planned=["second"]),
        ])
        self.assertEqual(result["coverage_counts"], {"paired": 3, "one_version": 1})
        self.assertEqual(result["previous_counts"], {"needs_replay": 3})
        self.assertEqual(result["paired_pending"], ["g"])
        self.assertEqual((result["tested"], result["confirmed"], result["score_percent"]), (0, 0, None))

    def test_schedule_disagreement_is_preserved_and_only_replayed_trials_supply_credit(self):
        reach = {"reader": {v: [0, 1] for v in VERSIONS}}
        rows = [dict(row, planned=row["paired"]) for row in map_sites(self.head[0], reach)]
        after = [[trial("a", "value_change", True), trial("c"), trial("d")]]
        result = inspect(self.base, self.head, after=after, dispatch=(set(reach), rows))
        self.assertEqual((result["confirmed"], result["tested"]), (1, 1))
        self.assertEqual(result["changed_coverage_counts"], {"paired": 1, "mixed": 1, "no_hits": 1})
        self.assertEqual(result["sites"][1]["coverage"]["mixed_profiles"], ["reader"])
        with self.assertRaisesRegex(ValueError, "inventory mismatch"):
            inspect(self.base, self.head, dispatch=(set(reach), rows[:-1]))
        rows[0]["paired"] = []
        with self.assertRaisesRegex(ValueError, "two K2 controls"):
            inspect(self.base, self.head, dispatch=(set(reach), rows))

    def test_dispatch_requires_a_separate_checkout_and_pinned_full_hybrid_manifest(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            with self.assertRaisesRegex(ValueError, "separate trusted"):
                load_dispatch("plan", folder, folder, "bundle")
            request = dict(schema=1, purpose="current-hybrid", options={"hybrid": 4}, original=None)
            path = folder / "manifest.json"
            path.write_text(json.dumps(request))
            with self.assertRaisesRegex(ValueError, "pinned"):
                verify(folder, "different", "plan")
            for key, value in [("pilot_sites", ["a"]), ("pilot", 4), ("max_sites", 1), ("per_site", 1)]:
                data = dict(request, options={"hybrid": 4, key: value})
                path.write_text(json.dumps(data))
                with self.assertRaisesRegex(ValueError, "full hybrid"):
                    verify(folder, digest(data), "plan")

    def test_one_changed_version_includes_the_entire_method_despite_matching_id(self):
        result = inspect(self.base, self.head)
        self.assertEqual(result["categories"], {"new": 2, "modified": 1})
        self.assertEqual(result["removed_method_sites"], ["b"])
        self.assertEqual(result["denominator"], 3)
        self.assertIsNone(result["score_percent"])

    def test_debug_offset_and_id_churn_do_not_create_new_mutations(self):
        moved = inventory(("read", "x", "AB"), ("removed", "b", "CD"))
        for target in moved[0]["sites"][0]["targets"].values():
            target.update(instruction=21, line=7)
        result = inspect(self.base, moved)
        self.assertEqual(result["categories"], {"unchanged": 2})
        self.assertEqual(result["denominator"], 0)
        self.assertEqual((result["minimum"], result["target"]), (0, 0))
        self.assertIsNone(result["score_percent"])

    def test_first_witnesses_preserve_earlier_evidence_and_count_each_unchanged_position_once(self):
        base = inventory(("read", "abcde", "AB"), ("changed", "f", "CD"))
        head = inventory(("read", "ghijk", "AB"), ("changed", "f", "DC"))
        before = [[trial("a", "survived"), trial("b", "survived", profile="other"), trial("c", "compiler_error"),
                   trial("d", reached=VERSIONS), trial("e"), trial("f", "survived")]]
        after = [trial(key, "value_change", True) for key in "fghijk"]
        second = [trial(key, "value_change", True, profile="second") for key in "fghijk"]
        result = inspect(base, head, before, [after, second, after])
        states = ["same_profile_survived", "other_profile_survived", "unconfirmed", "paired_pending", "not_paired"]
        self.assertEqual(result["first_witness_counts"], {state: 1 for state in states})
        rows = result["first_witnesses"]
        self.assertEqual([(r["base"], r["head"], r["state"]) for r in rows], list(zip("abcde", "ghijk", states)))
        self.assertEqual(rows[1]["previous"], {"other": ["survived"]})
        self.assertEqual(rows[2]["previous"], {"reader": ["compiler_error"]})
        self.assertTrue(all(r["current"] == ["reader", "second"] for r in rows))
        self.assertEqual((result["denominator"], result["confirmed"]), (1, 1))
        self.assertEqual(inspect(base, head, after=[after])["first_witnesses"], [])

    def test_first_witnesses_distinguish_mixed_trials_and_skip_retained_and_uncredited_changes(self):
        plan = inventory(("read", "abcd", "AB"))
        before = [[trial("a", "survived"), trial("b", "survived"), trial("c", "value_change", True), trial("d")],
                  [trial("a", "timed_out"), trial("b"), trial("c"), trial("d")]]
        after = [[trial("a", "value_change", True), trial("b", "value_change", True),
                  trial("c", "value_change", True, profile="other"), trial("d", "value_change")],
                 [trial("a"), trial("b", "survived"), trial("c"), trial("d")]]
        result = inspect(plan, plan, before, after)
        self.assertEqual(result["first_witness_counts"], {"mixed": 2})
        self.assertEqual([r["head"] for r in result["first_witnesses"]], ["a", "b"])
        self.assertEqual(result["first_witnesses"][0]["previous"], {"reader": ["survived", "timed_out"]})
        self.assertEqual(result["previous_counts"], {"retained": 1})
        self.assertEqual(result["confirmed"], 0)
        self.assertIsNone(result["score_percent"])

    def test_changed_pairing_on_identical_bytecode_keeps_ambiguous_sites(self):
        base = inventory(("read", "ab", "AB"))
        head = inventory(("read", "cd", "AB"))
        for site in head[0]["sites"]:
            target = site["targets"][VERSIONS[-1]]
            target["instruction"] = 1 - target["instruction"]
        result = inspect(base, head, after=[[trial("c", "survived"), trial("d", "survived")]])
        self.assertEqual(result["categories"], {"ambiguous": 2})
        self.assertEqual(result["denominator"], 2)
        self.assertIsNone(result["score_percent"])

    def test_partial_pilots_never_drop_unreached_sites_or_double_count_a_witness(self):
        data = [trial("a", "value_change", True), trial("c", "compiler_error"), trial("d")]
        result = inspect(self.base, self.head, after=[data, data])
        self.assertEqual((result["tested"], result["confirmed"], result["unpaired"]), (2, 1, 1))
        self.assertIsNone(result["score_percent"])
        self.assertAlmostEqual(result["lower_bound_percent"], 100 / 3)
        full = inspect(self.base, self.head, after=[data], full_campaign=True)
        self.assertAlmostEqual(full["score_percent"], 100 / 3)
        self.assertEqual((full["minimum"], full["target"]), (2, 3))
        self.assertNotIn("passed", full)
        self.assertNotIn("target_met", full)

    def test_paired_unexecuted_site_is_scheduled_and_uncredited_changes_are_excluded(self):
        data = [trial("a", "diagnostic_change"), trial("c", "application_error"), trial("d", reached=VERSIONS)]
        result = inspect(self.base, self.head, after=[data])
        self.assertEqual(result["paired_pending"], ["d"])
        self.assertEqual(result["confirmed"], 0)
        self.assertIsNone(result["score_percent"])

    def test_followups_separate_untested_sites_from_untried_alternatives_and_remove_witnesses(self):
        prior = [trial("a", "value_change", True), trial("c", "compiler_error"), trial("d", reached=VERSIONS)]
        other = [trial(k, profile="other", reached=VERSIONS) for k in "acd"]
        result = inspect(self.base, self.head, after=[prior, other, other])
        self.assertEqual(result["changed_coverage_counts"], {"paired": 3})
        self.assertEqual(result["followups"], [
            dict(profile="other", pending=["d"], alternatives=["c"]),
            dict(profile="reader", pending=["d"], alternatives=[]),
        ])
        self.assertEqual((result["denominator"], result["confirmed"], result["tested"]), (3, 1, 2))
        self.assertIsNone(result["score_percent"])

    def test_pilots_never_retest_a_pair_or_suggest_a_witness_or_conflicting_control(self):
        first = [trial("a", "value_change", True), trial("c", "compiler_error"), trial("d", reached=VERSIONS)]
        keys = [trial(k, profile="keys", reached=VERSIONS) for k in "acd"]
        second = [trial("a"), trial("c"), trial("d", reached=VERSIONS[:1])]
        result = inspect(self.base, self.head, after=[first, keys, second])
        original = json.dumps(result)
        proposal = bounded_followups(result["sites"], 2, 20)
        self.assertEqual(proposal["pilots"], [dict(profile="keys", pilot_sites=["d", "c"])])
        self.assertEqual(proposal["methods"], 1)
        self.assertEqual(json.dumps(result), original)

    def test_pilots_require_stable_paired_controls_and_positive_limits(self):
        left = [trial(k, profile="keys", reached=VERSIONS[:1]) for k in "acd"]
        right = [trial("a", profile="keys", reached=VERSIONS[1:]), trial("c", profile="keys"),
                 trial("d", profile="keys")]
        slots = [trial("a", profile="slots"), trial("c", profile="slots", reached=VERSIONS[1:]),
                 trial("d", profile="slots")]
        rows = inspect(self.base, self.head, after=[left, right, slots])["sites"]
        self.assertEqual(bounded_followups(rows, 1, 6)["pilots"], [])
        for limits in [(0, 1), (2, -1)]:
            with self.assertRaises(ValueError):
                bounded_followups(rows, *limits)

    def test_pilots_select_distinct_methods_then_scarce_pairs_independent_of_row_order(self):
        full = [trial(k, profile="keys", reached=VERSIONS) for k in "acd"]
        extra = [trial(k, profile="slots", reached=VERSIONS if k == "c" else ()) for k in "acd"]
        rows = inspect(self.base, self.head, after=[full, extra])["sites"]
        proposal = bounded_followups(rows, 1, 5)
        self.assertEqual(proposal, bounded_followups(rows[::-1], 1, 5))
        self.assertEqual(proposal, dict(profile_limit=1, marked_limit=5, eligible=3, selected=2, methods=2,
                                        unavailable_profiles=[],
                                        marked_passes=4, pilots=[dict(profile="keys", pilot_sites=["a", "d"])]))
        rows[2]["method"] = (*rows[1]["method"][:2], "(I)Z")
        self.assertEqual(bounded_followups(rows, 1, 6)["methods"], 3)

    def test_pilot_pass_limits_include_both_k2s_history_edits_and_multi_unit_inputs(self):
        samples = [[trial(k, profile=name, reached=VERSIONS if k == key else ()) for k in "acd"]
                   for name, key in [("header-history", "a"), ("parent-rows", "c")]]
        rows = inspect(self.base, self.head, after=samples)["sites"]
        self.assertEqual(bounded_followups(rows, 2, 5)["eligible"], 0)
        self.assertEqual(bounded_followups(rows, 1, 14)["pilots"], [dict(profile="parent-rows", pilot_sites=["c"])])
        self.assertEqual(bounded_followups(rows, 2, 13)["selected"], 1)
        self.assertEqual(bounded_followups(rows, 2, 14)["marked_passes"], 14)

    def test_pilots_reuse_hybrid_preferences_once_per_site(self):
        head = inventory(("dispatchBridge", "ab", "AA"))
        for site in head[0]["sites"]:
            for target in site["targets"].values():
                target["path"] = "InterfaceBridge.kt"
        suite = [trial(k, profile="suite", reached=VERSIONS) for k in "ab"]
        args = [trial("a", profile="binary-arguments", reached=VERSIONS),
                trial("b", "survived", profile="binary-arguments")]
        rows = inspect(self.base, head, after=[suite, args])["sites"]
        self.assertEqual(bounded_followups(rows, 2, 8)["pilots"], [
            dict(profile="binary-arguments", pilot_sites=["a"]), dict(profile="suite", pilot_sites=["b"])])

    def test_pilots_avoid_dispatch_pairs_without_removing_them_from_the_inventory(self):
        reach = {"slots": {v: [0, 1, 2] for v in VERSIONS}, "keys": {v: [0, 1] for v in VERSIONS}}
        rows = [dict(row, planned=["slots"]) for row in map_sites(self.head[0], reach)]
        rows[1]["planned"] = ["keys"]
        before = [[trial("a", "value_change", True, profile="slots"), trial("b")]]
        dispatch = set(reach), rows
        result = inspect(self.base, self.head, before, dispatch=dispatch, suggest_pilots=(2, 4))
        suggestion = result.pop("suggestion")
        self.assertEqual(result, inspect(self.base, self.head, before, dispatch=dispatch))
        self.assertEqual(result["paired_pending"], list("acd"))
        self.assertEqual(suggestion["scheduled_pairs_skipped"], 3)
        self.assertEqual(suggestion["pilots"], [
            dict(profile="keys", pilot_sites=["a"]), dict(profile="slots", pilot_sites=["c"])])
        for row in rows:
            row["planned"] = row["paired"]
        exhausted = inspect(self.base, self.head, before, dispatch=dispatch, suggest_pilots=(2, 4))
        self.assertEqual(exhausted["suggestion"]["pilots"], [])
        self.assertEqual(exhausted["suggestion"]["scheduled_pairs_skipped"], 5)

    def test_retired_inputs_remain_in_followups_but_cannot_be_scheduled(self):
        samples = [[trial(k, profile="retired", reached=VERSIONS) for k in "acd"]]
        result = inspect(self.base, self.head, after=samples)
        proposal = bounded_followups(result["sites"], 2, 10)
        self.assertEqual(proposal["unavailable_profiles"], ["retired"])
        self.assertEqual(proposal["pilots"], [])
        self.assertEqual(result["followups"], [dict(profile="retired", pending=list("acd"), alternatives=[])])

    def test_base_credit_only_guides_selection_in_the_same_method_and_operator(self):
        base = inventory(("read", "a", "AB"))
        head = inventory(("read", "z", "CB"))
        credited = [trial("a", "value_change", True, profile="slots")]
        conflict = [trial("a", "survived", profile="slots")]
        controls = [[trial("z", profile=name, reached=VERSIONS)] for name in ("keys", "slots")]

        def choice(before):
            report = inspect(base, head, before, controls, suggest_pilots=(1, 2))
            suggestion = report.pop("suggestion")
            self.assertEqual(report, inspect(base, head, before, controls))
            self.assertEqual((report["tested"], report["confirmed"]), (0, 0))
            return suggestion["pilots"]

        default = [dict(profile="keys", pilot_sites=["z"])]
        self.assertEqual(choice([]), default)
        self.assertEqual(choice([credited]), [dict(profile="slots", pilot_sites=["z"])])
        self.assertEqual(choice([credited, conflict]), default)
        head[0]["sites"][0]["operation"] = "boolean-test"
        self.assertEqual(choice([credited]), default)

    def test_changed_coverage_distinguishes_unmeasured_disjoint_single_and_empty_inputs(self):
        empty = inspect(self.base, self.head)
        self.assertEqual(empty["changed_coverage_counts"], {"not_measured": 3})
        left = [trial("a", reached=VERSIONS[:1]), trial("c", reached=VERSIONS[:1]), trial("d")]
        right = [trial("a", profile="other", reached=VERSIONS[1:]), trial("c", profile="other"),
                 trial("d", profile="other")]
        result = inspect(self.base, self.head, after=[left, right])
        self.assertEqual(result["changed_coverage_counts"], {"disjoint": 1, "one_version": 1, "no_hits": 1})
        self.assertEqual([row["coverage"]["versions"] for row in result["sites"]],
                         [list(VERSIONS), list(VERSIONS[:1]), []])
        self.assertEqual(result["followups"], [])

    def test_changed_inputs_require_stable_paired_coverage_without_hiding_conflicts(self):
        first = [trial("a", reached=VERSIONS), trial("c", reached=VERSIONS[:1]), trial("d", reached=VERSIONS)]
        second = [trial("a"), trial("c", reached=VERSIONS[1:]), trial("d", reached=VERSIONS[1:])]
        extra = [trial(k, profile="other", reached=VERSIONS if k == "d" else ()) for k in "acd"]
        result = inspect(self.base, self.head, after=[first, second, extra])
        self.assertEqual(result["changed_coverage_counts"], {"mixed": 2, "paired": 1})
        self.assertTrue(all(row["coverage"]["mixed_profiles"] == ["reader"] for row in result["sites"]))
        self.assertEqual(result["followups"], [dict(profile="other", pending=["d"], alternatives=[])])
        self.assertEqual(result["paired_pending"], ["a", "d"])
        self.assertEqual(result["confirmed"], 0)

    def test_same_profile_must_be_repeated_before_flagging_a_possible_loss(self):
        before = [[trial("a", "value_change", True), trial("b")]]
        for name, status in [("other", "needs_replay"), ("reader", "unconfirmed_on_repeat")]:
            after = [[trial("a", "survived", profile=name), trial("b")]]
            result = inspect(self.base, self.base, before, after)
            self.assertEqual(result["previous_witnesses"][0]["state"], status)

    def test_new_detector_can_retain_a_site_while_the_old_witness_regresses(self):
        baseline = [trial("a", "value_change", True), trial("b", "value_change", True)]
        head = [trial("a", "value_change", True, "other"), trial("b", "value_change", True, "other")]
        retry = [trial("a", "survived"), trial("b", "compiler_error")]
        result = inspect(self.base, self.base, [baseline], [head, retry])
        self.assertEqual(result["previous_counts"], {"retained": 2})
        self.assertEqual(result["observation_counts"], {"survived": 1, "unconfirmed": 1})
        a, b = result["previous_witnesses"]
        self.assertEqual(a["current"], ["other"])
        self.assertEqual(b["observations"]["reader"]["after"], [
            dict(status="compiler_error", key=None, digest=None),
        ])
        self.assertEqual(result["confirmed"], 0)

    def test_public_pairs_ignore_uncredited_traces_and_detect_changes_even_when_the_site_moves(self):
        base = [trial("a", "value_change", True), trial("b", "value_change", True)]
        head = [trial("x", "value_change", True), trial("b", "value_change", True)]
        head[0]["observations"]["reader"]["witnesses"]["trace"] = ["first", "second"]
        head[1]["observations"]["reader"]["witnesses"]["application"][1] = "receipt|different"
        moved = inventory(("read", "x", "AB"), ("removed", "b", "CD"))
        result = inspect(self.base, moved, [base], [head[::-1], head[::-1]])
        self.assertEqual(result["observation_counts"], {"reproduced": 1, "changed": 1})
        b, x = result["previous_witnesses"]
        self.assertEqual((x["base"], x["head"]), ("a", "x"))
        observation = b["observations"]["reader"]
        self.assertNotEqual(observation["before"][0]["digest"], observation["after"][0]["digest"])
        self.assertEqual(observation["changed_parts"], ["mutant"])
        self.assertNotIn("changed_parts", x["observations"]["reader"])
        self.assertNotIn("trace", str(result))

    def test_control_changes_do_not_look_like_a_mutant_only_change(self):
        baseline = [trial(k, "value_change", True) for k in "ab"]
        current = [trial(k, "value_change", True) for k in "ab"]
        for row in current:
            row["observations"]["reader"]["witnesses"]["application"][0] = "receipt|new"
        current[1]["observations"]["reader"]["witnesses"]["application"][1] = "receipt|new-wrong"
        result = inspect(self.base, self.base, [baseline], [current, current])
        self.assertEqual(result["previous_counts"], {"retained": 2})
        self.assertEqual(result["observation_counts"], {"changed": 2})
        self.assertEqual([r["observations"]["reader"]["changed_parts"] for r in result["previous_witnesses"]],
                         [["control"], ["control", "mutant"]])
        self.assertNotIn("receipt|", str(result))

    def test_different_suite_probes_are_distinct_even_with_identical_output(self):
        def campaign(probe):
            row = trial("a", "value_change", True, "suite")
            row["observations"]["suite"]["witnesses"] = {probe: ["1|0|yes", "1|0|no"]}
            return [row, trial("b")]

        result = inspect(self.base, self.base, [campaign("keys/true")], [campaign("labels/true")])
        self.assertEqual(result["observation_counts"], {"changed": 1})
        check = result["previous_witnesses"][0]["observations"]["suite"]
        self.assertEqual(check["after"][0]["key"], "labels/true")
        self.assertEqual(check["changed_parts"], ["key"])

    def test_paired_pending_missing_and_mixed_trials_remain_separate(self):
        base = [trial(k, "value_change", True) for k in "ab"]
        head = [trial("a", reached=VERSIONS), trial("b")]
        result = inspect(self.base, self.base, [base], [head])
        self.assertEqual(result["observation_counts"], {"paired_pending": 1, "no_paired_evidence": 1})
        self.assertEqual(result["coverage_counts"], {"paired": 1, "no_hits": 1})
        mixed = inspect(self.base, self.base, [base], [base, [trial("a", "survived"), trial("b")]])
        self.assertEqual(mixed["observation_counts"], {"mixed": 1, "reproduced": 1})
        self.assertNotIn("changed_parts", mixed["previous_witnesses"][0]["observations"]["reader"])

    def test_reruns_group_moved_positions_by_previous_input_and_require_fresh_coverage(self):
        baseline = [[trial(k, "value_change", True, name) for k in "ab"] for name in ("reader", "catalog")]
        moved = inventory(("read", "x", "AB"), ("removed", "b", "CD"))
        coverage = [trial("b", "survived"), trial("x", reached=VERSIONS)]
        alternate = [trial(k, "value_change", True, "other") for k in "bx"]
        result = inspect(self.base, moved, baseline, [alternate, coverage, coverage])
        self.assertEqual(result["previous_counts"], {"retained": 2})
        self.assertEqual(result["reruns"], [
            dict(profile="catalog", needs_control=["b", "x"], pilot_sites=[]),
            dict(profile="reader", needs_control=[], pilot_sites=["x"]),
        ])
        self.assertEqual(result["confirmed"], 0)
        self.assertEqual(result["denominator"], 0)

    def test_reruns_skip_mixed_evidence_and_unpaired_or_already_executed_inputs(self):
        baseline = [[trial(k, "value_change", True) for k in "ab"]]
        coverage = [trial("a", reached=VERSIONS), trial("b", reached=[VERSIONS[0]])]
        for second in ([trial("a"), trial("b")], [trial("a", "compiler_error"), trial("b")]):
            self.assertEqual(inspect(self.base, self.base, baseline, [coverage, second])["reruns"], [])
        conflict = [trial("a", "survived"), trial("b")]
        self.assertEqual(inspect(self.base, self.base, [*baseline, conflict], [coverage])["reruns"], [])
        self.assertEqual(inspect(self.base, self.head, baseline)["reruns"], [])

    def test_recovery_inputs_follow_moved_sites_without_granting_new_credit(self):
        baseline = [[trial(k, "value_change", True) for k in "ab"]]
        moved = inventory(("read", "x", "AB"), ("removed", "b", "CD"))
        repeat = [trial("b", "compiler_error"), trial("x", "survived")]
        candidates = [trial(k, profile="catalog", reached=VERSIONS) for k in "bx"]
        attempted = [trial("b", "survived", profile="other"), trial("x", profile="other", reached=VERSIONS)]
        result = inspect(self.base, moved, baseline, [repeat, candidates, candidates, attempted])
        self.assertEqual(result["recovery_inputs"], [
            dict(profile="catalog", survived=["x"], unconfirmed=["b"], lost_coverage=[]),
            dict(profile="other", survived=["x"], unconfirmed=[], lost_coverage=[]),
        ])
        self.assertEqual(result["reruns"], [])
        self.assertEqual(result["previous_counts"], {"unconfirmed_on_repeat": 2})
        self.assertEqual(result["confirmed"], 0)
        self.assertIsNone(result["score_percent"])

    def test_recovery_separates_lost_coverage_from_pending_or_contradictory_evidence(self):
        baseline = [[trial(k, "value_change", True) for k in "ab"]]
        candidates = [trial(k, profile="other", reached=VERSIONS) for k in "ab"]
        missed = [trial("a"), trial("b", reached=VERSIONS[:1])]
        result = inspect(self.base, self.base, baseline, [candidates, missed])
        self.assertEqual(result["recovery_inputs"], [
            dict(profile="other", survived=[], unconfirmed=[], lost_coverage=["a", "b"]),
        ])
        pending = [trial(k, reached=VERSIONS) for k in "ab"]
        mixed = [trial("a", profile="other"), trial("b", profile="other", reached=VERSIONS[1:])]
        for controls in ([], [pending], [pending, missed], [missed, mixed], [missed, baseline[0]]):
            with self.subTest(controls=controls):
                result = inspect(self.base, self.base, baseline, [candidates, *controls])
                self.assertEqual(result["recovery_inputs"], [])

    def test_another_original_witness_must_be_accounted_for_before_suggesting_recovery(self):
        baseline = [[trial(k, "value_change", True, name) for k in "ab"] for name in ("reader", "catalog")]
        repeat = [trial(k, "survived") for k in "ab"]
        alternatives = [trial(k, profile="other", reached=VERSIONS) for k in "ab"]
        achieved = [trial(k, "value_change", True, "extra") for k in "ab"]
        failure = [trial(k, "application_error", profile="catalog") for k in "ab"]
        for controls in ([], [failure, achieved], [failure, baseline[1]]):
            result = inspect(self.base, self.base, baseline, [repeat, alternatives, *controls])
            self.assertEqual(result["recovery_inputs"], [])
        result = inspect(self.base, self.base, baseline, [repeat, failure, alternatives])
        self.assertEqual(result["recovery_inputs"], [
            dict(profile="other", survived=[], unconfirmed=["a", "b"], lost_coverage=[]),
        ])

    def test_missing_private_or_identical_observations_cannot_verify_a_repeat(self):
        for key, evidence in [("trace", {"trace": [1, 2]}), ("application", {}),
                              ("application", {"application": ["same", "same"]})]:
            row = trial("a", "value_change", True)
            row["credit"]["witness"] = key
            row["observations"]["reader"]["witnesses"] = evidence
            with self.assertRaises(ValueError):
                inspect(self.base, self.base, [[row, trial("b")]])

    def test_only_a_correctly_labeled_public_diagnostic_can_repeat(self):
        row = trial("a", "diagnostic_change", True)
        ledger = [[row, trial("b")]]
        with self.assertRaises(ValueError):
            inspect(self.base, self.base, ledger)
        row["observations"]["reader"]["witnesses"] = {"REPORT.calls": [2, 1]}
        row["credit"]["witness"] = "REPORT.calls"
        result = inspect(self.base, self.base, ledger, ledger)
        self.assertEqual(result["observation_counts"], {"reproduced": 1})
        row["observations"]["reader"]["status"] = "value_change"
        with self.assertRaises(ValueError):
            inspect(self.base, self.base, ledger)

    def test_public_warning_changes_keep_the_control_distinct_from_the_mutant(self):
        def replay(warning):
            row = trial("a", "diagnostic_change", True)
            row["credit"]["witness"] = "REPORT.fallback"
            row["observations"]["reader"]["witnesses"] = {"REPORT.fallback": [[], [warning]]}
            return [row, trial("b")]

        result = inspect(self.base, self.base, [replay("9:48 createInstance")], [replay("14:39 createInstance")])
        check = result["previous_witnesses"][0]["observations"]["reader"]
        self.assertEqual(check["changed_parts"], ["mutant"])
        self.assertNotIn("createInstance", str(check))

    def test_invalid_credits_and_partial_inventories_are_rejected(self):
        for status in ("compiler_error", "timed_out", "survived", "version_disagreement"):
            with self.assertRaises(ValueError):
                inspect(self.base, self.base, after=[[trial("a", status, True), trial("b")]])
        with self.assertRaises(ValueError):
            inspect(self.base, self.base, after=[[trial("a")]])
        self.head[0]["selected"].pop()
        with self.assertRaises(ValueError):
            inspect(self.base, self.head)

    def test_control_manifest_pins_the_inputs_even_if_they_miss_every_site(self):
        with TemporaryDirectory() as root:
            manifest = dict(profiles=["reader"])
            path = Path(root) / "manifest.json"
            path.write_text(json.dumps(manifest))
            self.assertEqual(measured_profiles(root, digest(manifest)), {"reader"})
            path.write_text(json.dumps(dict(profiles=["other"])))
            with self.assertRaises(ValueError):
                measured_profiles(root, digest(manifest))

    def test_unmeasured_control_is_distinct_from_a_missing_hit_on_one_or_both_compilers(self):
        before = [[trial("a", "value_change", True), trial("b", "value_change", True)]]
        moved = inventory(("read", "x", "AB"), ("removed", "b", "CD"))
        for version in VERSIONS:
            head = [trial("b"), trial("x", reached=[version])]
            result = inspect(self.base, moved, before, [head, head])
            self.assertEqual(result["coverage_counts"], {"no_hits": 1, "one_version": 1})
            b, x = result["previous_witnesses"]
            self.assertEqual(b["coverage"]["reader"]["hits"], [[]])
            self.assertEqual(x["coverage"]["reader"]["hits"], [[version]])
            self.assertEqual(result["observation_counts"], {"no_paired_evidence": 2})
        other = [trial(k, "value_change", True, "other") for k in "bx"]
        result = inspect(self.base, moved, before, [other])
        self.assertEqual(result["coverage_counts"], {"not_measured": 2})
        self.assertEqual(result["previous_counts"], {"retained": 2})

    def test_complementary_one_sided_controls_never_become_a_paired_trial(self):
        before = [[trial("a", "value_change", True), trial("b")]]
        heads = [[trial("a", reached=[v]), trial("b")] for v in VERSIONS]
        result = inspect(self.base, self.base, before, heads)
        self.assertEqual(result["coverage_counts"], {"mixed": 1})
        self.assertEqual(result["observation_counts"], {"no_paired_evidence": 1})
        self.assertEqual(result["confirmed"], 0)
        heads[0][0]["paired"] = ["reader"]
        with self.assertRaises(ValueError):
            inspect(self.base, self.base, before, heads)
