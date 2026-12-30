from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, digest
from compiler_version_paths import classify, coverage, requests


class VersionPathsTest(unittest.TestCase):
    def setUp(self):
        sites = [dict(id=key, owner="Probe", method="run", descriptor="()I", scope="body", operation="zero-test",
                      opcode=153, targets={v: dict(instruction=i * 3 + j) for j, v in enumerate(VERSIONS)})
                 for i, key in enumerate("abcd")]
        self.plan = dict(sites=sites, selected=list("abcd"), versions=list(VERSIONS), population="full")
        self.flags = [f"flag\t{v}\tVersion\tread\t{i}" for i, v in enumerate(VERSIONS)]
        kinds = ["guarded", "open", "open", "guarded_callers", "no_direct_caller", "no_direct_caller", "open", "open"]
        self.answers = [key + "\t" + kind for (_, _, key), kind in zip(requests(self.plan), kinds, strict=True)]

    def test_one_sided_flags_and_unused_helpers_are_hints_only(self):
        first, second = VERSIONS
        hits = {key: {v: [] for v in VERSIONS} for key in "abcd"}
        hits["a"][second] = ["example"]
        result = classify(self.plan, self.flags + self.answers, hits)
        self.assertEqual((result["denominator"], result["distinct"]), (4, 3))
        self.assertEqual(result["flags"], {"Version.read": {first: False, second: True}})
        self.assertEqual(result["sites"]["a"]["paths"], {first: "guarded"})
        self.assertEqual(result["sites"]["b"]["paths"], {second: "guarded_callers"})
        self.assertEqual(result["sites"]["c"]["paths"], {v: "no_direct_caller" for v in VERSIONS})
        self.assertEqual(result["counts"][first], {"guarded": 1, "no_direct_caller": 1})
        for key in "abc":
            with self.assertRaisesRegex(ValueError, "contradicts"):
                classify(self.plan, self.flags + self.answers, hits | {key: {v: ["example"] for v in VERSIONS}})

    def test_callback_hint_needs_a_guard_and_cannot_override_a_real_hit(self):
        first, second = VERSIONS
        answers = [r.replace("guarded_callers", "guarded_receiver") for r in self.answers]
        result = classify(self.plan, self.flags + answers)
        self.assertEqual(result["sites"]["b"]["paths"], {second: "guarded_receiver"})
        self.assertEqual(result["denominator"], 4)
        hits = {key: {first: [], second: []} for key in "abcd"}
        hits["b"][second] = ["example"]
        with self.assertRaisesRegex(ValueError, "contradicts"):
            classify(self.plan, self.flags + answers, hits)
        with self.assertRaisesRegex(ValueError, "classification"):
            classify(self.plan, [r.replace("\tguarded", "\topen") if r.endswith("\tguarded") else r
                                 for r in answers])

    def test_reject_incomplete_instructions_duplicate_flags_and_unpaired_plans(self):
        for flags in ([], self.flags[:1], self.flags * 2, [f[:-1] + "1" for f in self.flags]):
            with self.assertRaises(ValueError):
                classify(self.plan, flags + self.answers)
        for replies in (self.answers[1:], self.answers * 2, self.answers[::-1],
                        [r.replace("153", "154") for r in self.answers],
                        [r.replace("open", "invalid") for r in self.answers]):
            with self.assertRaises(ValueError):
                classify(self.plan, self.flags + replies)
        for change in (dict(selected=list("abc")), dict(population="sample"), dict(versions=VERSIONS[:1])):
            with self.assertRaises(ValueError):
                classify(self.plan | change, self.flags + self.answers)

    def test_cross_check_pins_the_coverage_table_to_both_control_and_compiler(self):
        with TemporaryDirectory() as work:
            folder = Path(work)
            (folder / "compiler").mkdir()
            routes = [dict(id=key, profiles={v: ["input"] for v in VERSIONS}) for key in "abcd"]
            compiler = dict(plan=digest(self.plan))
            manifest = dict(compiler=digest(compiler), routes=digest(routes))
            save(folder / "compiler/manifest.json", compiler)
            save(folder / "manifest.json", manifest)
            save(folder / "routes.json", routes)
            pin = digest(manifest)
            self.assertEqual(coverage(self.plan, folder, pin)["a"], routes[0]["profiles"])
            for plan, expected in ((self.plan, "wrong"), (self.plan | dict(compiler="other"), pin)):
                with self.assertRaisesRegex(ValueError, "Wrong pinned"):
                    coverage(plan, folder, expected)
            routes[0]["profiles"][VERSIONS[-1]] = []
            save(folder / "routes.json", routes)
            with self.assertRaisesRegex(ValueError, "Wrong pinned"):
                coverage(self.plan, folder, pin)
