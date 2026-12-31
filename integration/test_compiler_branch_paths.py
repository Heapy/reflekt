from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_branch_paths import VERSIONS, branches, classify, digest, file_hash, inspect


class BranchPathsTest(unittest.TestCase):
    def setUp(self):
        self.site = dict(id="a", scope="body", owner="A", method="check", descriptor="()V",
                         targets={v: dict(instruction=i + 12, path="plugin/Check.kt") for i, v in enumerate(VERSIONS)},
                         opcode=153, operation="boolean-test")
        self.other = dict(id="b", scope="body", operation="boolean-return")
        self.plan = dict(sites=[self.site, self.other], selected=["a", "b"], population="full", versions=list(VERSIONS))
        self.lines = [f"{v}\tA\tcheck\t()V\t{i + 12}\t153\ttarget_throws" for i, v in enumerate(VERSIONS)]

    def test_isolate_failed_checks_without_changing_population(self):
        gaps = dict(purpose="survivor-triage-no-score", plan=digest(self.plan), denominator=2, uncredited=1,
                    frozen_ceiling=2,
                    sites=[dict(id="a", availability="untried", outcomes=["compiler_error"],
                                trials={"links": "compiler_error", "scope": "compiler_error"})])
        result = classify(self.plan, branches(self.lines), gaps)
        self.assertEqual(result["denominator"], 2)
        self.assertEqual(result["counts"], {"target_throws": {
            "bodies": 1, "uncredited": 1, "untried": 1, "compiler_error": 1, "only_compiler_errors": 1, "trials": 2,
        }})
        self.assertEqual(result["sensitivity"]["frozen"]["if_both_uncredited"], 1)
        for change in (dict(plan="other"), dict(denominator=1), dict(sites=gaps["sites"] * 2),
                       dict(frozen_ceiling=1)):
            with self.assertRaises(ValueError):
                classify(self.plan, branches(self.lines), gaps | change)

    def test_conditional_ceilings_count_each_uncredited_site_once_and_preserve_credits(self):
        adapter = "plugin/symbols/AdapterContract.kt"
        invoker = "plugin/symbols/InvokerContract.kt"
        for target in self.site["targets"].values():
            target["path"] = adapter
        sites = [self.site]
        for key, path in zip("bcdef", [invoker, adapter, "other/AdapterContract.kt", "plugin/Check.kt", invoker],
                             strict=True):
            sites.append(dict(self.other, id=key, targets={v: dict(path=path) for v in VERSIONS}))
        sites[4]["targets"][VERSIONS[0]]["path"] = invoker
        plan = dict(self.plan, sites=sites, selected=list("abcdef"))
        states = ["untried", "exhausted", "disjoint", "exhausted", "untried"]
        rows = [dict(id=key, availability=state, artifacts="unchanged", outcomes=["survived"],
                     trials={"links": "survived"}) for key, state in zip("abcde", states, strict=True)]
        rows[2].update(artifacts="no_survival", outcomes=[], trials={})
        gaps = dict(purpose="survivor-triage-no-score", plan=digest(plan), denominator=6,
                    uncredited=5, frozen_ceiling=3, sites=rows)
        lines = [self.lines[0], self.lines[1].replace("target_throws", "other")]
        report = classify(plan, branches(lines), gaps)
        self.assertEqual(report["denominator"], 6)
        limits = report["sensitivity"]
        self.assertEqual((limits["throwing"], limits["overlap"]), (1, 1))
        self.assertEqual(limits["contracts"]["symbols/AdapterContract.kt"], {
            "uncredited": 2, "unpaired": 1, "trials": {"survived": 1},
            "artifacts": {"unchanged": 1, "no_survival": 1},
        })
        self.assertEqual(limits["contracts"]["symbols/InvokerContract.kt"]["uncredited"], 1)
        self.assertEqual(limits["frozen"], dict(unconstrained=3, if_throwing_uncredited=2,
                                               if_contracts_uncredited=2, if_both_uncredited=2))
        self.assertEqual(limits["retry_all_paired"], dict(unconstrained=5, if_throwing_uncredited=4,
                                                         if_contracts_uncredited=3, if_both_uncredited=3))
        self.assertNotIn("sensitivity", classify(plan, branches(lines)))
        with self.assertRaisesRegex(ValueError, "complete paired body inventory"):
            classify(dict(plan, sites=[*sites, sites[0]]), branches(lines))

    def test_collection_fast_paths_are_paired_advisory_hints_only(self):
        branches_by_id = []
        sites = []
        cases = ["normal", "contract", "one-sided", "unpaired", "exhausted", "credited"]
        for i, label in enumerate(cases):
            name = chr(ord("a") + i)
            path = "plugin/symbols/InvokerContract.kt" if label == "contract" else "plugin/Check.kt"
            sites.append(dict(self.site, id=name, method=label, operation="zero-test",
                              targets={v: dict(instruction=i, path=path) for v in VERSIONS}))
            for v in VERSIONS:
                hint = "other" if label == "one-sided" and v == VERSIONS[0] else "empty_shortcut"
                branches_by_id.append(f"{v}\tA\t{label}\t()V\t{i}\t153\t{hint}")
        plan = dict(self.plan, sites=sites, selected=list("abcdef"))
        rows = [dict(id=k, availability=a, artifacts="unchanged", trials={"types": "survived"}, outcomes=["survived"])
                for k, a in zip("abcde", ["untried"] * 3 + ["one_version", "exhausted"], strict=True)]
        rows[3].update(artifacts="no_survival", trials={}, outcomes=[])
        gaps = dict(purpose="survivor-triage-no-score", plan=digest(plan), denominator=6,
                    uncredited=5, frozen_ceiling=4, sites=rows)
        report = classify(plan, branches(branches_by_id), gaps)
        self.assertEqual(report["denominator"], 6)
        self.assertEqual(report["counts"]["target_difference"], {"bodies": 1, "uncredited": 1,
                                                                 "survived": 1, "untried": 1, "trials": 1})
        self.assertEqual(report["counts"]["empty_shortcut"]["bodies"], 5)
        self.assertEqual(report["sensitivity"]["frozen"]["unconstrained"], 4)
        self.assertEqual(report["sensitivity"]["empty_shortcuts"], {
            "uncredited": 4, "unpaired": 1, "exhausted": 1, "overlap": 1,
            "artifacts": {"unchanged": 3, "no_survival": 1}, "trials": {"survived": 3},
            "frozen_with_contracts_and_throws": 2, "retry_all_paired_with_contracts_and_throws": 2,
        })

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
