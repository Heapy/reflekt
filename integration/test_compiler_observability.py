import csv
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_audit import requests
from compiler_mutation.plan import VERSIONS
from compiler_observability import map_sites, write_map


class CompilerObservabilityTest(unittest.TestCase):
    def setUp(self):
        def site(key):
            return dict(id=key, owner="Generator", scope="body", operation="null-test", method="generate",
                        targets={v: dict(path="Source.kt", line=10) for v in VERSIONS})

        self.plan = dict(selected=list("abcd"), sites=[site(k) for k in "abcd"], population="full", compiler="jar")
        self.profiles = {"suite": dict(zip(VERSIONS, ([0, 1], [0, 2]))),
                         "classes": dict(zip(VERSIONS, ([0, 2], [1, 2])))}

    def test_map_retains_unreached_sites_and_separates_cross_profile_hits(self):
        with TemporaryDirectory() as tmp:
            out = Path(tmp)
            result = write_map(out, self.plan, self.profiles)
            self.assertEqual(result, json.loads((out / "observability.json").read_text()))
            self.assertEqual((result["total"], result["paired"], result["cross_profile_only"]), (4, 2, 1))
            self.assertEqual((result["possible_trials"], result["reached_trials"]), (16, 8))
            self.assertNotIn("killed", result)
            with (out / "observability.tsv").open() as stream:
                rows = list(csv.DictReader(stream, delimiter="\t"))
            self.assertEqual([r["id"] for r in rows], self.plan["selected"])
            self.assertEqual([r["paired"] for r in rows], ["suite", "", "classes", ""])
            self.assertEqual([rows[1][v] for v in VERSIONS], ["suite", "classes"])
            self.assertEqual([rows[3][v] for v in VERSIONS], ["", ""])

    def test_invalid_inputs_cannot_drop_rows_or_join_incomplete_versions(self):
        for plan in (dict(self.plan, population="pilot"), dict(self.plan, selected=list("abc")),
                     dict(self.plan, selected=list("abcda"))):
            with self.assertRaises(ValueError):
                map_sites(plan, self.profiles)
        invalid = [{}, {"suite": {VERSIONS[0]: [0]}}]
        for hits in ([], [-1], [4], [1, 1], [False]):
            invalid.append({"suite": {v: hits for v in VERSIONS}})
        for profiles in invalid:
            with self.assertRaises(ValueError):
                map_sites(self.plan, profiles)

    def test_map_only_never_accepts_mutant_requests(self):
        self.assertEqual(requests(self.plan, ["suite", "lite"], True), {"suite": {}, "lite": {}})
        for cases in (["classes=a"], ["suite", "suite"], ["unknown"]):
            with self.assertRaises(ValueError):
                requests(self.plan, cases, True)
        with self.assertRaises(ValueError):
            requests(self.plan, ["suite=a"])


if __name__ == "__main__":
    unittest.main()
