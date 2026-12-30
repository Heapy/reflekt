import unittest

from compiler_incremental_score import VERSIONS, report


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


def trial(key, status=None, credit=False, profile="reader"):
    return dict(id=key, paired=[profile] if status else [],
                observations={profile: dict(status=status)} if status else {},
                credit=dict(profile=profile, witness="application") if credit else None)


class IncrementalScoreTest(unittest.TestCase):
    def setUp(self):
        self.base = inventory(("read", "a", "AB"), ("removed", "b", "CD"))
        self.head = inventory(("read", "a", "AC"), ("added", "cd", "EF"))

    def test_one_changed_version_includes_the_entire_method_despite_matching_id(self):
        result = report(self.base, self.head)
        self.assertEqual(result["categories"], {"new": 2, "modified": 1})
        self.assertEqual(result["removed_method_sites"], ["b"])
        self.assertEqual(result["denominator"], 3)
        self.assertIsNone(result["score_percent"])

    def test_debug_offset_and_id_churn_do_not_create_new_mutations(self):
        moved = inventory(("read", "x", "AB"), ("removed", "b", "CD"))
        for target in moved[0]["sites"][0]["targets"].values():
            target.update(instruction=21, line=7)
        result = report(self.base, moved)
        self.assertEqual(result["categories"], {"unchanged": 2})
        self.assertEqual(result["denominator"], 0)
        self.assertEqual((result["minimum"], result["target"]), (0, 0))
        self.assertIsNone(result["score_percent"])

    def test_changed_pairing_on_identical_bytecode_keeps_ambiguous_sites(self):
        base = inventory(("read", "ab", "AB"))
        head = inventory(("read", "cd", "AB"))
        for site in head[0]["sites"]:
            target = site["targets"][VERSIONS[-1]]
            target["instruction"] = 1 - target["instruction"]
        result = report(base, head, after=[[trial("c", "survived"), trial("d", "survived")]])
        self.assertEqual(result["categories"], {"ambiguous": 2})
        self.assertEqual(result["denominator"], 2)
        self.assertIsNone(result["score_percent"])

    def test_partial_pilots_never_drop_unreached_sites_or_double_count_a_witness(self):
        data = [trial("a", "value_change", True), trial("c", "compiler_error"), trial("d")]
        result = report(self.base, self.head, after=[data, data])
        self.assertEqual((result["tested"], result["confirmed"], result["unpaired"]), (2, 1, 1))
        self.assertIsNone(result["score_percent"])
        self.assertAlmostEqual(result["lower_bound_percent"], 100 / 3)
        full = report(self.base, self.head, after=[data], full_campaign=True)
        self.assertAlmostEqual(full["score_percent"], 100 / 3)
        self.assertEqual((full["minimum"], full["target"]), (2, 3))
        self.assertNotIn("passed", full)
        self.assertNotIn("target_met", full)

    def test_paired_unexecuted_site_is_scheduled_and_uncredited_changes_are_excluded(self):
        data = [trial("a", "diagnostic_change"), trial("c", "application_error"), trial("d")]
        data[-1]["paired"] = ["reader"]
        result = report(self.base, self.head, after=[data])
        self.assertEqual(result["paired_pending"], ["d"])
        self.assertEqual(result["confirmed"], 0)
        self.assertIsNone(result["score_percent"])

    def test_same_profile_must_be_repeated_before_flagging_a_possible_loss(self):
        before = [[trial("a", "value_change", True), trial("b")]]
        for name, status in [("other", "needs_replay"), ("reader", "unconfirmed_on_repeat")]:
            after = [[trial("a", "survived", profile=name), trial("b")]]
            result = report(self.base, self.base, before, after)
            self.assertEqual(result["previous_witnesses"][0]["state"], status)

    def test_invalid_credits_and_partial_inventories_are_rejected(self):
        for status in ("compiler_error", "timed_out", "survived", "version_disagreement"):
            with self.assertRaises(ValueError):
                report(self.base, self.base, after=[[trial("a", status, True), trial("b")]])
        with self.assertRaises(ValueError):
            report(self.base, self.base, after=[[trial("a")]])
        self.head[0]["selected"].pop()
        with self.assertRaises(ValueError):
            report(self.base, self.head)
