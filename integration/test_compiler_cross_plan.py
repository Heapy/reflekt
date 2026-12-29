from copy import deepcopy
from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_cross_plan import inventory, propose, read_campaign
from compiler_mutation.plan import VERSIONS, digest


def campaign(keys=("a", "b"), credit=True):
    sites = []
    ledger = []
    for slot, key in enumerate(keys):
        targets = {v: dict(instruction=slot, line=7, path="Query.kt") for v in VERSIONS}
        sites.append(dict(id=key, scope="body", owner="Query", method="run", descriptor="()I", opcode=154,
                          operation="boolean-test", targets=targets))
        observations = {"links": {"status": "value_change"}} if credit else {}
        proof = dict(profile="links", witness="application") if credit else None
        ledger.append(dict(id=key, method="run", operation="boolean-test", slot=slot, paired=["links"],
                           observations=observations, credit=proof))
    return dict(sites=sites, selected=list(keys), population="full", versions=list(VERSIONS)), ledger


class CrossPlanTest(unittest.TestCase):
    def test_match_instructions_even_after_source_moves_and_never_rely_on_a_reused_id(self):
        original, original_ledger = campaign()
        original["sites"][1]["owner"] = "Helper"
        old = inventory(original, original_ledger, {})
        plan, ledger = campaign(("b", "c"), False)
        plan["sites"][1]["owner"] = "Helper"
        for t in plan["sites"][0]["targets"].values():
            t["line"] += 1
        plan["sites"][1]["targets"][VERSIONS[-1]]["instruction"] += 1
        result = propose(("old", old), ("new", inventory(plan, ledger, {})))
        self.assertEqual(result["profiles"], {"links": [dict(source="a", target="b", slot=0, reach="paired")]})
        self.assertEqual(result["shared_ids_with_different_coordinates"], 1)
        self.assertEqual((result["source_bodies"], result["target_bodies"]), (2, 2))
        self.assertNotIn("score", result)
        for field in ("owner", "method", "descriptor", "opcode", "operation"):
            changed = deepcopy(plan)
            changed["sites"][0][field] = "different"
            rows = deepcopy(ledger)
            if field in rows[0]:
                rows[0][field] = "different"
            self.assertFalse(propose(("old", old), ("new", inventory(changed, rows, {})))["profiles"])

    def test_a_changed_sibling_guard_invalidates_coincident_offsets_in_the_same_method(self):
        source = inventory(*campaign(), {})
        plan, ledger = campaign(credit=False)
        plan["sites"][1]["targets"][VERSIONS[-1]]["instruction"] += 1
        result = propose(("old", source), ("new", inventory(plan, ledger, {})))
        self.assertEqual(result["shared_coordinates"], 1)
        self.assertEqual(result["matched_method_sites"], 0)
        self.assertFalse(result["profiles"])

    def test_skip_target_wins_and_already_tried_inputs_including_supplements(self):
        original = campaign()
        extra = {"a": dict(before=[["links", "value_change"]], after=[["settings", "diagnostic_change"]],
                           witnesses=[dict(profile="settings", witness="REPORT.fallback")] * 2)}
        old = inventory(*original, extra)
        target, ledger = campaign(credit=False)
        ledger[0]["observations"]["links"] = {"status": "survived"}
        ledger[1].update(original[1][1])
        new = inventory(target, ledger, {})
        result = propose(("old", old), ("new", new))
        self.assertEqual(result["profiles"], {
            "settings": [dict(source="a", target="a", slot=0, reach="check_coverage")],
        })
        tried = {"a": dict(before=[["links", "survived"]], after=[["settings", "compiler_error"]], witnesses=[])}
        self.assertFalse(propose(("old", old), ("new", inventory(target, ledger, tried)))["profiles"])

    def test_reject_stale_duplicate_or_partial_evidence(self):
        plan, ledger = campaign()
        invalid = deepcopy(plan)
        invalid["sites"][1]["targets"] = invalid["sites"][0]["targets"]
        for p, rows, extra in [
            (invalid, ledger, {}), (plan, ledger[::-1], {}), (plan, ledger[:1], {}),
            (dict(plan, population="pilot"), ledger, {}), (plan, ledger, {"unknown": {}}),
            (plan, ledger, {"a": dict(before=[], after=[], witnesses=[])}),
            (plan, [dict(ledger[0], observations={}), ledger[1]], {}),
        ]:
            with self.assertRaises(ValueError):
                inventory(p, rows, extra)

    def test_pins_bind_plan_and_ledger_to_the_same_replay(self):
        plan, ledger = campaign()
        with TemporaryDirectory() as work:
            folder = Path(work)
            plan_file, results, replay = [folder / p for p in ("plan.json", "profile-results.json", "replay.json")]
            plan_file.write_text(json.dumps(plan))
            results.write_text(json.dumps(ledger))
            proof = dict(plan=digest(plan), denominator=2, purpose="survivor-triage-no-score",
                         results=sha256(results.read_bytes()).hexdigest())
            replay.write_text(json.dumps(proof))
            pin = sha256(replay.read_bytes()).hexdigest()
            args = plan_file, folder, replay, pin
            self.assertEqual(read_campaign(*args)[0], digest(plan))
            for path in (plan_file, replay, results):
                data = path.read_bytes()
                path.write_text("{}")
                with self.assertRaises(ValueError):
                    read_campaign(*args)
                path.write_bytes(data)
