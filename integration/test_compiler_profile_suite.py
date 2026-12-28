from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, file_hash
from compiler_mutation.runner import artifact
from compiler_profile_grade import witness
from compiler_profile_routes import route
from compiler_profile_suite import decide, read
from test_compiler_profile_routes import population


def pair(data):
    return dict.fromkeys(VERSIONS, data)


def sample(value, unrelated="ok"):
    return {"class.companion/false": "7|1|" + value, "class.companion/true": "7|1|RECEIVER",
            "other/false": "8|1|" + unrelated, "other/true": "8|1|RECEIVER"}


class SuiteProfileTest(unittest.TestCase):
    def setUp(self):
        self.control = dict(status="ok", samples=sample("true"), java=[], coverage="consistent",
                            hits=[], trace="trace", artifact="original")
        self.before = pair((self.control, [1, 3]))
        self.mutant = dict(self.control, samples=sample("false"), hits=[3], artifact="mutated")

    def confirm(self, trial):
        def selected(result):
            return {k: v for k, v in result["samples"].items() if k.startswith("class.companion/")}
        isolated = dict(name="class.companion", control=selected(self.control), mutated=selected(trial))
        return dict(trial, hits=[], isolated=isolated)

    def test_isolated_normal_response_must_reproduce_on_both_versions(self):
        changed = pair(self.mutant)
        self.assertEqual(decide(self.before, 3, changed), {"status": "repeat", "scenario": "class.companion"})
        plain = self.confirm(self.mutant)
        positive = decide(self.before, 3, changed, pair(plain))
        self.assertEqual(positive, dict(status="value_change",
                                        witnesses={"class.companion/false": ["7|1|true", "7|1|false"]}))
        self.assertEqual(witness("suite", positive), "application")
        for bad in (dict(plain, isolated=None), dict(plain, artifact="different"), dict(plain, hits=[3]),
                    dict(status="compiler_error")):
            repeat = dict(pair(plain), **{VERSIONS[0]: bad})
            with self.subTest(bad=bad):
                self.assertEqual(decide(self.before, 3, changed, repeat)["status"], "unstable")
        different = dict(changed)
        different[VERSIONS[0]] = dict(self.mutant, samples=sample("other"))
        self.assertEqual(decide(self.before, 3, different)["status"], "version_disagreement")
        with self.assertRaises(ValueError):
            decide(self.before, 3, different, pair(plain))

    def test_preserve_isolated_value_but_never_score_an_exception(self):
        failure = "ERROR [java.lang.IllegalArgumentException]"
        trial = dict(self.mutant, samples=sample(failure))
        denied = decide(self.before, 3, pair(trial))
        self.assertEqual(denied["status"], "application_error")
        self.assertIsNone(witness("suite", denied))
        unrelated = dict(self.mutant, samples=sample("false", failure))
        verified = decide(self.before, 3, pair(unrelated), pair(self.confirm(unrelated)))
        self.assertEqual(witness("suite", verified), "application")
        self.assertEqual(verified["versions"][VERSIONS[0]]["exceptions"], {"other/false": "8|1|" + failure})
        trial = dict(self.mutant, samples={**sample("false"), "class.companion/true": "7|1|" + failure})
        self.assertEqual(decide(self.before, 3, pair(trial))["status"], "application_error")

    def test_only_confirmed_published_metrics_can_kill(self):
        status = dict(self.control, artifact="different", trace="unrelated", hits=[3])
        self.assertEqual(decide(self.before, 3, pair(status))["status"], "survived")
        broken = dict(status, coverage=dict(expected="50.0%", actual="49.9%"))
        verdict = decide(self.before, 3, pair(broken), pair(dict(broken, hits=[])))
        self.assertEqual(witness("suite", verdict), "REPORT.supportedCoverage")
        with self.assertRaises(ValueError):
            witness("suite", dict(status="diagnostic_change", witnesses={"trace": ["old", "new"]}))
        with self.assertRaises(ValueError):
            witness("suite", dict(status="value_change", witnesses={
                "class.companion/false": ["7|1|true", "7|1|ERROR [java.lang.IllegalStateException]"]}))

    def test_one_sided_timeout_and_wrong_markers_remain_blocking(self):
        for failure, expected in ((dict(status="timed_out"), "timed_out"),
                                  (dict(self.mutant, hits=[1]), "harness_error")):
            trials = pair(self.mutant)
            trials[VERSIONS[-1]] = failure
            self.assertEqual(decide(self.before, 3, trials)["status"], expected)

    def test_hybrid_pairs_focused_profile_with_fresh_suite_only_where_both_are_reached(self):
        plan = population("abc")
        for site in plan["sites"]:
            for target in site["targets"].values():
                target["path"] = "MemberLookupFusion.kt"
        reach = {"selectors": pair([0, 1]), "suite": pair([0, 2]), "generic": pair([0, 1])}
        table = route(plan, reach, {}, list(reach), shards=1, hybrid=2)
        self.assertEqual([r["planned"] for r in table], [["selectors", "suite"], ["selectors", "generic"], ["suite"]])

    def test_successful_receipt_requires_verified_compiled_output(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "classes").mkdir()
            (root / "classes/program.class").write_bytes(b"untampered")
            (root / "compiler.log").write_text("Reflekt mutation site 3\n")
            (root / "application.log").write_text("unused")
            receipt = {"compile": 0, "application": 0, "timeout": None, "classes": artifact(root / "classes"),
                       "logs": {f.name: file_hash(f) for f in root.glob("*.log")}}
            save(root / "receipt.json", receipt)
            (root / "classes/program.class").write_bytes(b"tampered")
            with self.assertRaises(ValueError):
                read(root, "marked", 3)


if __name__ == "__main__":
    unittest.main()
