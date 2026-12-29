from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_branch_paths import VERSIONS, branches, classify, digest, file_hash, inspect


class BranchPathsTest(unittest.TestCase):
    def setUp(self):
        self.site = dict(id="a", scope="body", owner="A", method="check", descriptor="()V",
                         targets={v: dict(instruction=i + 12) for i, v in enumerate(VERSIONS)},
                         opcode=153, operation="boolean-test")
        self.other = dict(id="b", scope="body", operation="boolean-return")
        self.plan = dict(sites=[self.site, self.other], selected=["a", "b"], population="full", versions=list(VERSIONS))
        self.lines = [f"{v}\tA\tcheck\t()V\t{i + 12}\t153\ttarget_throws" for i, v in enumerate(VERSIONS)]

    def test_isolate_failed_checks_without_changing_population(self):
        gaps = dict(purpose="survivor-triage-no-score", plan=digest(self.plan), denominator=2, uncredited=1,
                    sites=[dict(id="a", availability="untried", outcomes=["compiler_error"],
                                trials={"links": "compiler_error", "scope": "compiler_error"})])
        result = classify(self.plan, branches(self.lines), gaps)
        self.assertEqual(result["denominator"], 2)
        self.assertEqual(result["counts"], {"target_throws": {
            "bodies": 1, "uncredited": 1, "untried": 1, "compiler_error": 1, "only_compiler_errors": 1, "trials": 2,
        }})
        for change in (dict(plan="other"), dict(denominator=1), dict(sites=gaps["sites"] * 2)):
            with self.assertRaises(ValueError):
                classify(self.plan, branches(self.lines), gaps | change)

    def test_differing_paths_cannot_be_collapsed_into_a_paired_hint(self):
        self.lines[0] = self.lines[0].replace("target_throws", "iterator")
        result = classify(self.plan, branches(self.lines))
        self.assertEqual(result["counts"], {"target_difference": {"bodies": 1}})
        self.assertEqual(result["sites"][0]["paths"], dict(zip(VERSIONS, ("iterator", "target_throws"))))

    def test_require_exact_original_instructions_on_both_targets(self):
        with self.assertRaises(ValueError):
            branches(self.lines * 2)
        for lines in (self.lines[:1], [self.lines[0], self.lines[1].replace("153", "154")],
                      [self.lines[0].replace("()V", "()I"), self.lines[1]]):
            with self.assertRaisesRegex(ValueError, "Missing original"):
                classify(self.plan, branches(lines))

    def test_check_pins_before_launch(self):
        with TemporaryDirectory() as work:
            jar = Path(work) / "compiler"
            jar.write_bytes(b"fixture")
            self.plan.update(compiler=file_hash(jar), classpath={VERSIONS[-1]: dict(compiler=["different"])})
            pin = digest(self.plan)
            with self.assertRaisesRegex(ValueError, "pinned K2"):
                inspect(self.plan, pin, jar, jar)
            with self.assertRaisesRegex(ValueError, "Wrong compiler"):
                inspect(self.plan, "another", jar, jar)
            jar.write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "Wrong compiler"):
                inspect(self.plan, pin, jar, jar)
