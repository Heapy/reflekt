import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_mutation.evidence import classify, save
from compiler_mutation.plan import VERSIONS, file_hash
from compiler_mutation.runner import artifact
from compiler_profile_grade import witness
from compiler_profile_routes import route
from compiler_profile_suite import decide, read
from test_compiler_profile_routes import population
from test_compiler_evidence import receipt


def pair(data):
    return dict.fromkeys(VERSIONS, data)


def sample(value, unrelated="ok"):
    return {"class.companion/false": "7|1|" + value, "class.companion/true": "7|1|RECEIVER",
            "other/false": "8|1|" + unrelated, "other/true": "8|1|RECEIVER"}


WARNING = ("io.heapy.reflekt|io.heapy.reflekt.index.IndexKt unavailableDeclaration|WARNING|"
           "Reflekt skipped specimen.Mark because specimen/ReflektAnnotation_62cba76840378ffa42e832b9 "
           "is missing from the runtime classpath\n")


class SuiteStreamTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def trial(self, name, stderr="", *, marked=True, scenario=None, noise=""):
        folder = self.root / name
        receipt(folder, marked=marked, changed=("class.literal",) if marked else (), scenario=scenario, noise=noise)
        (folder / "classes").mkdir()
        (folder / "classes/sample.class").write_bytes(b"fixture")
        if marked:
            stdout = folder / "application.log"
            stdout.write_text(stdout.read_text().replace("class.companion|false|1|1|same",
                "class.companion|false|1|1|ERROR [java.lang.NoClassDefFoundError, java.lang.ClassNotFoundException]"))
        if stderr is not None:
            (folder / "application.stderr.log").write_text(stderr)
        if scenario:
            for role in ("control", "mutated"):
                (folder / f"{role}.stderr.log").write_text("")
        self.refresh(folder)
        return folder

    @staticmethod
    def refresh(folder):
        row = json.loads((folder / "receipt.json").read_text())
        row.update(classes=artifact(folder / "classes"), logs={f.name: file_hash(f) for f in folder.glob("*.log")})
        save(folder / "receipt.json", row)

    def test_missing_generated_annotation_is_uncredited_even_with_other_changes(self):
        control = read(self.trial("control", marked=False), "control")
        marked = read(self.trial("missing", WARNING), "marked", 0)
        outcome = decide(pair((control, [0])), 0, pair(marked))
        self.assertEqual(outcome["status"], "application_error")
        self.assertIsNone(witness("suite", outcome))
        for version in VERSIONS:
            data = outcome["versions"][version]
            self.assertEqual(data["differences"], {"class.literal/false": ["1|1|same", "1|1|different"]})
            self.assertEqual(list(data["exceptions"]), ["class.companion/false"])
            self.assertEqual(data["warnings"], {"application": [WARNING.rstrip()]})

    def test_missing_annotation_factory_is_an_application_failure_without_kill_credit(self):
        message = ("io.heapy.reflekt|io.heapy.reflekt.index.IndexKt unavailableDeclaration|WARNING|"
                   "Reflekt skipped kotlin.jvm.JvmStatic because kotlin/jvm/ReflektAnnotationFactory_"
                   "cdf75f2f7f3b204d0ed7cf9f is missing from the runtime classpath\n")
        control = read(self.trial("control", marked=False), "control")
        failure = read(self.trial("factory", message), "marked", 0)
        outcome = decide(pair((control, [0])), 0, pair(failure))
        self.assertEqual(outcome["status"], "application_error")
        self.assertIsNone(witness("suite", outcome))
        for version in VERSIONS:
            self.assertEqual(outcome["versions"][version]["warnings"], {"application": [message.rstrip()]})
        for i, malformed in enumerate((message.replace("cdf75", "fff75"), message.replace("kotlin/jvm/", "kotlin/"),
                                       message.replace("JvmStatic", "JvmField"), message.rstrip(),
                                       message.replace("WARNING", "ERROR"), message + "noise\n")):
            self.assertEqual(read(self.trial(str(i), malformed), "marked", 0)["status"], "harness_error")

    def test_foreign_stderr_or_damaged_stdout_cannot_be_a_known_warning(self):
        for i, line in enumerate(("noise\n", WARNING + "trailing noise\n", WARNING.replace("WARNING", "SEVERE"),
                                  WARNING.replace("specimen/", "arbitrary/"), WARNING.replace("ReflektAnnotation", "Class"),
                                  WARNING.replace("IndexKt", "SomeOtherFile"), WARNING.rstrip())):
            self.assertEqual(read(self.trial(str(i), line), "marked", 0)["status"], "harness_error")
        self.assertEqual(read(self.trial("corrupt", WARNING, noise="noise\n"), "marked", 0)["status"], "harness_error")
        self.assertEqual(read(self.trial("bad-slot", WARNING), "marked", 7)["status"], "harness_error")

    def test_all_stderr_files_are_required_and_checked_even_for_isolated_runs(self):
        with self.assertRaises(ValueError):
            read(self.trial("absent", None), "marked", 0)
        folder = self.trial("isolated", marked=False, scenario="class.literal")
        self.assertEqual(read(folder, "plain")["status"], "ok")
        error = folder / "control.stderr.log"
        error.write_text("malformed\n")
        with self.assertRaises(ValueError):
            read(folder, "plain")
        self.refresh(folder)
        self.assertEqual(read(folder, "plain")["status"], "harness_error")
        error.unlink()
        self.refresh(folder)
        with self.assertRaises(ValueError):
            read(folder, "plain")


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

    def test_wrapped_target_error_is_not_an_application_value(self):
        key = "method.targetFailure/false"
        cause = "66|1|java.lang.IllegalStateException/inside target"
        nested = "66|1|java.lang.reflect.InvocationTargetException/null"
        control = dict(self.control, samples={key: cause, "method.targetFailure/true": "66|1|RECEIVER"})
        trial = dict(self.mutant, samples={**control["samples"], key: nested})
        before = pair((control, [3]))
        for result in (nested, "66|1|null", "66|1|java.lang.IllegalStateException/changed"):
            with self.subTest(result=result):
                mutated = dict(trial, samples={**trial["samples"], key: result})
                self.assertEqual(classify(control, mutated)["status"], "application_error")
                decision = decide(before, 3, pair(mutated))
                self.assertEqual(decision["status"], "application_error")
                self.assertEqual(decision["versions"][VERSIONS[0]]["exceptions"], {key: result})
        self.assertIsNone(witness("suite", dict(status="value_change", witnesses={key: [cause, nested]})))
        self.assertEqual(decide(before, 3, pair(dict(control, hits=[3])))["status"], "survived")

    def test_normal_return_and_receiver_observations_remain_independent_of_target_errors(self):
        key = "method.targetFailure/false"
        cause = "66|1|java.lang.IllegalStateException/inside target"
        control = dict(self.control, samples={key: cause, "method.targetFailure/true": "66|1|RECEIVER"})
        for response in ("66|1|no failure", "66|2|java.lang.IllegalStateException/inside target"):
            samples = {**control["samples"], key: response}
            trial = dict(self.mutant, samples=samples)
            isolated = dict(name="method.targetFailure", control=control["samples"], mutated=samples)
            out = decide(pair((control, [3])), 3, pair(trial), pair(dict(trial, hits=[], isolated=isolated)))
            self.assertEqual(witness("suite", out), "application")

    def test_exception_only_difference_does_not_shadow_an_independent_probe(self):
        key = "method.targetFailure/false"
        control = dict(self.control, samples={**self.control["samples"], key: "66|1|java.lang.IllegalStateException/x"})
        trial = dict(self.mutant, samples={**control["samples"], key: "66|1|null", "other/false": "8|1|changed"})
        outcome = decide(pair((control, [3])), 3, pair(trial))
        self.assertEqual(outcome, dict(status="repeat", scenario="other"))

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
