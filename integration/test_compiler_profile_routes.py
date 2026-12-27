from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import json

from compiler_mutation.evidence import save, score
from compiler_mutation.plan import VERSIONS, digest, file_hash
from compiler_profile_routes import history, route, summarize


def population(keys):
    return dict(population="full", versions=list(VERSIONS), selected=list(keys), sites=[
        dict(id=k, method="method", owner="Class", operation="test", scope="body",
             targets={v: dict(path="Source.kt", line=i + 1) for v in VERSIONS}) for i, k in enumerate(keys)])


def pair(status):
    return {v: dict(status=status) for v in VERSIONS}


class ProfileRoutesTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.plan = population("abcde")
        self.before = population("abcdx")
        self.rows = [dict(id=k, status=s, versions=pair(s))
                     for k, s in zip("abcdx", ["survived", "uncovered", "compiler_error", "uncovered", "uncovered"])]
        self.previous = {row["id"]: row["status"] for row in self.rows}
        self.profiles = ["hidden", "selectors", "enums"]
        self.reach = {
            "hidden": {v: [1, 2] for v in VERSIONS},
            "selectors": {v: [0, 1, 4] for v in VERSIONS},
            "enums": {VERSIONS[0]: [2, 3], VERSIONS[1]: [2]},
        }

    def freeze(self):
        save(self.root / "plan.json", self.before)
        save(self.root / "results.json", self.rows)
        summary = dict(plan=digest(self.before), result=score(self.rows, 5))
        save(self.root / "summary.json", summary)
        return digest(self.before), file_hash(self.root / "results.json"), file_hash(self.root / "summary.json")

    def test_pins_both_original_artifacts_and_rechecks_population(self):
        plan, raw, summary_sha = self.freeze()
        self.assertEqual(history(self.root, plan, raw, summary_sha), self.previous)
        for key, sha in ((plan, "unknown"), ("unknown", raw)):
            with self.assertRaises(ValueError):
                history(self.root, key, sha, summary_sha)
        summary = self.root / "summary.json"
        save(summary, dict(json.loads(summary.read_text()), compiler="unrelated"))
        with self.assertRaises(ValueError):
            history(self.root, plan, raw, summary_sha)
        original = self.before, self.rows
        for edit in ("reordered", "pilot", "empty", "wrong_status", "added_body", "one_version"):
            with self.subTest(edit=edit), self.assertRaises(ValueError):
                self.before, self.rows = deepcopy(original)
                if edit == "reordered":
                    self.rows.reverse()
                elif edit == "pilot":
                    self.before["population"] = "pilot"
                elif edit == "empty":
                    self.before["selected"] = []
                elif edit == "wrong_status":
                    self.rows[0]["status"] = "compiler_error"
                elif edit == "added_body":
                    self.before["sites"].append(dict(id="z", scope="body"))
                else:
                    self.rows[0]["versions"].pop(VERSIONS[0])
                history(self.root, *self.freeze())

    def assign(self, **kw):
        return route(self.plan, self.reach, self.previous, self.profiles, **{"shards": 2, **kw})

    def test_all_paired_inputs_preserve_priority_unreachable_and_both_populations(self):
        table = self.assign()
        self.assertEqual(table, self.assign())
        by_key = {row["id"]: row for row in table}
        self.assertEqual(list(by_key), list("abcde"))
        self.assertEqual(by_key["b"]["planned"], ["hidden", "selectors"])
        self.assertEqual(by_key["c"]["planned"], ["hidden", "enums"])
        self.assertEqual(by_key["d"]["paired"], [])
        self.assertIsNone(by_key["d"]["shard"])
        self.assertEqual(by_key["d"]["profiles"][VERSIONS[0]], ["enums"])
        self.assertIsNone(by_key["e"]["previous"])
        self.assertEqual({row["shard"] for row in table}, {0, 1, None})
        report = summarize(table, self.previous)
        self.assertEqual(report["current"], 5)
        self.assertEqual(report["historical"]["denominator"], 5)
        self.assertEqual(report["removed"], ["x"])
        self.assertEqual(report["new"], ["e"])
        self.assertEqual(report["available_pairs"], 6)
        self.assertEqual(report["planned_pairs"], 6)
        self.assertEqual(report["marked_compilers"], 16)
        self.assertEqual(report["max_repeated_compilers"], 16)
        self.assertNotIn("score", report)

    def test_budget_and_profile_order_do_not_cut_the_denominator(self):
        table = self.assign(max_sites=2, per_site=1)
        self.assertEqual(len(table), 5)
        chosen = {r["id"]: r["planned"] for r in table if r["planned"]}
        self.assertEqual(chosen, {"b": ["hidden"], "e": ["selectors"]})
        planned = summarize(table, self.previous)
        self.assertEqual(planned["available_pairs"] - planned["planned_pairs"], 4)
        self.assertEqual(planned["marked_compilers"], 6)
        self.assertEqual(planned["planned_sites"], 2)

    def test_bad_routing_inputs_do_not_silently_drop_work(self):
        for args in (dict(shards=0), dict(shards=5), dict(max_sites=0), dict(per_site=False),
                     dict(per_site=0), dict(max_sites=1)):
            with self.subTest(args=args), self.assertRaises(ValueError):
                self.assign(**args)
        for profiles in (["enums"], self.profiles + ["enums"], [*self.profiles, "unknown"]):
            with self.assertRaises(ValueError):
                route(self.plan, self.reach, self.previous, profiles, shards=1)


if __name__ == "__main__":
    unittest.main()
