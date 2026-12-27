from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest

from compiler_corroboration import application_candidates, candidate_group, compiler_failure, messages_delta
from compiler_mutation.evidence import save
from compiler_mutation.plan import file_hash
from compiler_mutation.runner import SOURCES, SampleError
from compiler_replica import CASES, check_replica
from compiler_replica_cases import (
    DIAGNOSTICS, EXPECTED, check_observations, diagnostic_contract, expected_trial, pair, portable_errors,
)
from compiler_replica_check import confirm, trial


def case(name):
    key, = [k for k, scenario in CASES.items() if scenario == name]
    return key


def matrix():
    values = {}
    for name in re.findall(r'\bprobe\("([^"]+)"\)', SOURCES[-1].read_text()):
        if name in EXPECTED:
            values.update(pair(name))
        else:
            values.update({name + "/false": "1|1|value", name + "/true": "1|1|RECEIVER"})
    return values


def lines(values):
    result = []
    for key, value in values.items():
        name, reject = key.split("/")
        result.append(f"sample|{name}|{reject}|{value}")
    return "\n".join(result) + "\n"


def write_trial(folder, key, *, marked=False, extra="", **changes):
    folder.mkdir(parents=True, exist_ok=True)
    name = CASES[key]
    logs = {"compiler": "Reflekt mutation site 9\n" if marked else "",
            "application": lines({**matrix(), **expected_trial(key)})}
    receipt = dict(compile=0, application=0, timeout=None, classes="0" * 64)
    if not marked:
        logs.update(control=lines(pair(name)), mutated=lines(expected_trial(key)) + extra)
        receipt.update(scenario=name, control=0, mutated=0)
    for label, message in logs.items():
        (folder / f"{label}.log").write_text(message)
    receipt["logs"] = {p.name: file_hash(p) for p in folder.glob("*.log")}
    save(folder / "receipt.json", {**receipt, **changes})


class PairEvidence(unittest.TestCase):
    def test_only_the_requested_change_is_permitted_in_both_processes(self):
        name = "constructor.defaults"
        key = case(name)
        clean = matrix()
        after = expected_trial(key)
        isolated = dict(control=pair(name), mutated=after)
        changed = {**clean, **after}
        check_observations(key, clean, changed, isolated)
        false_key = name + "/false"
        for wrong in (
            "14|1|ERROR [java.lang.IllegalArgumentException]",
            "14|1|ERROR [java.lang.reflect.InvocationTargetException, java.lang.NullPointerException]",
            "14|1|ERROR [java.lang.LinkageError]",
            "14|1|ERROR [unknown.Failure]",
            after[false_key].replace("14|1|", "14|2|"),
            after[false_key].replace("14|1|", "0|1|"),
        ):
            with self.subTest(wrong=wrong), self.assertRaises(ValueError):
                forged = {**after, false_key: wrong}
                check_observations(key, clean, {**clean, **forged}, dict(isolated, mutated=forged))
        for forged in ({"class.annotations/false": "10|1|[]"}, {"new/false": "0|1|0"},
                       {name + "/true": "14|1|ERROR [java.lang.IllegalArgumentException]"}):
            with self.assertRaises(ValueError):
                check_observations(key, clean, {**changed, **forged}, isolated)
            with self.assertRaises(ValueError):
                check_observations(key, clean, changed, dict(isolated, mutated={**after, **forged}))
        with self.assertRaises(ValueError):
            check_observations(key, clean, changed, dict(isolated, control=after))

    def test_candidate_matching_also_checks_the_rejected_receiver(self):
        name = "literal.ctor"
        original, changed = pair(name), expected_trial(case(name))
        self.assertEqual(len(application_candidates(original, changed)), 1)
        for invalid in ("45|0|RECEIVER", "46|1|RECEIVER", "45|1|wrong"):
            damaged = {**changed, name + "/true": invalid}
            self.assertFalse(application_candidates(original, damaged))

    def test_inspection_keeps_mixed_or_unexplained_outputs_separate(self):
        clean = matrix()
        trial = {**clean, **expected_trial(case("literal.ctor"))}

        def group(*rows):
            return candidate_group([clean, clean], rows)

        self.assertEqual(group(trial, trial), "single_pair_candidate")
        self.assertEqual(group(clean, trial), "no_shared_pair")
        for extra, expected in (
            (expected_trial(case("constructor.binary")), "unexplained_exception"),
            (expected_trial(case("constructor.defaults")), "multiple_pairs"),
            (expected_trial(case("portable.create")), "linkage_or_vm"),
            ({"literal.ctor/false": "45|1|ERROR [unknown.Failure]"}, "unexplained_exception"),
            ({"class.annotations/false": "10|1|[]"}, "other_changes"),
        ):
            changed = {**trial, **extra}
            self.assertEqual(group(changed, changed), expected)

    def test_linkage_is_a_negative_control_even_after_two_successful_repeats(self):
        key = case("portable.create")
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "control").mkdir()
            (root / "control/compiler.log").write_text("")
            write_trial(root / key / "marked", key, marked=True)
            for tag in ("first", "second"):
                write_trial(root / key / tag, key)
            self.assertEqual(confirm(key, 9, root, root, matrix()), "excluded_linkage")
            write_trial(root / key / "second", key, extra=lines(pair("report.java")))
            with self.assertRaises(SampleError):
                confirm(key, 9, root, root, matrix())

    def test_a_new_digest_cannot_legitimize_failed_controls_or_extra_output(self):
        key = case("literal.ctor")
        with TemporaryDirectory() as tmp:
            path = Path(tmp)
            for edit in (dict(compile=1), dict(application=1), dict(mutated=False), dict(control=1),
                         dict(timeout="compile"), dict(scenario="constructor.binary"), dict(classes="short")):
                write_trial(path, key, **edit)
                with self.subTest(edit=edit), self.assertRaises(ValueError):
                    trial(path, key)
            write_trial(path, key)
            (path / "compiler.log").write_text("Reflekt mutation site 9\n")
            with self.assertRaises(ValueError):
                trial(path, key)
            write_trial(path, key, extra="sample|literal.ctor|true|45|1|RECEIVER\n")
            with self.assertRaises(SampleError):
                trial(path, key)
            write_trial(path, key, extra="java.lang.RuntimeException: unexpected\n")
            with self.assertRaises(SampleError):
                trial(path, key)

    def test_compiler_rejection_requires_the_expected_exit_without_application_output(self):
        key = next(k for k, kind in DIAGNOSTICS.items() if kind == "rejected_class_literals")
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            compiler = root / "compiler.log"
            compiler.write_text("\n".join(portable_errors()))
            receipt = dict(compile=1, application=None, timeout=None, logs={compiler.name: file_hash(compiler)})
            save(root / "receipt.json", receipt)
            self.assertIsNone(trial(root, key)[0]["values"])
            for edit in (dict(compile=0), dict(compile=True), dict(compile=2), dict(application=0),
                         dict(timeout="compile"), dict(classes="0" * 64)):
                save(root / "receipt.json", {**receipt, **edit})
                with self.subTest(edit=edit), self.assertRaises(ValueError):
                    trial(root, key)
            save(root / "receipt.json", receipt)
            (root / "unrelated.txt").write_text("extra output")
            with self.assertRaises(ValueError):
                trial(root, key)

    def test_only_the_host_may_change_in_a_separate_replication(self):
        plan = dict(execution=dict(java={"os.name": "Linux"}, timeout=90), selected=["site"], compiler="original")
        host = dict(plan, execution=dict(java={"os.name": "Mac OS X"}, timeout=90))
        check_replica(plan, host)
        for changed in (dict(host, compiler="replacement"), dict(host, selected=[]),
                        dict(host, execution=dict(java=host["execution"]["java"], timeout=91))):
            with self.assertRaises(ValueError):
                check_replica(plan, changed)


class DiagnosticEvidence(unittest.TestCase):
    def setUp(self):
        self.summary = ("info: reflekt compilation report: calls=2 constants=0 direct=0 standard=1 "
                        "indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%")
        self.warning = "info: reflekt REPORT: name (indexed operation may require JVM fallback)"
        self.lines = [
            "Test.kt:3:8: info: reflekt decision 1 name Standard risk=false",
            "Test.kt:4:8: info: reflekt decision 2 name Indexed risk=true",
            "Test.kt:4:8: " + self.warning, self.summary,
        ]

    def test_exact_counts_locations_and_severity(self):
        broken = self.summary.replace("calls=2", "calls=0").replace("standard=1", "standard=-1")
        shifted = [line.split(": ", 1)[1] for line in self.lines[:-1]]
        errors = [self.lines[2].replace("info:", "error:")]
        cases = {
            "missing_positions": [*shifted, self.summary],
            "negative_count": [*self.lines[:-1], broken],
            "report_became_error": errors,
            "rejected_class_literals": portable_errors(),
        }
        self.assertEqual(set(cases), set(DIAGNOSTICS.values()))
        for kind, expected in cases.items():
            self.assertEqual(diagnostic_contract(kind, self.lines, expected), 1)
            for invalid in (self.lines, expected[:-1], [*expected, expected[-1]],
                            [*expected, "exception: java.lang.IllegalStateException"],
                            [*expected, "error: missing dependency"]):
                with self.subTest(kind=kind, invalid=invalid), self.assertRaises(ValueError):
                    diagnostic_contract(kind, self.lines, invalid)
        with self.assertRaises(ValueError):
            diagnostic_contract("report_became_error", self.lines, [errors[0].replace(":4:8:", ":4:9:")])
        with self.assertRaises(ValueError):
            diagnostic_contract("negative_count", self.lines, [*self.lines[:-1], broken.replace("=-1", "=-2")])

    def test_rejected_sites_point_at_the_original_portable_calls(self):
        source = SOURCES[-1].read_text().splitlines()
        probes = ("subtypes", "annotation", "create")
        calls = ("subtypesOf(Base::class)", "annotatedWith(Mark::class)", "catalogOf(Widget::class)")
        for diagnostic, probe, call in zip(portable_errors(), probes, calls, strict=True):
            path, row, column, _ = diagnostic.split(":", 3)
            self.assertEqual(path, "integration/compiler_mutation/Program.kt")
            location = int(row) - 1
            header = next(line for line in reversed(source[:location]) if 'probe("' in line)
            self.assertIn(f'probe("portable.{probe}")', header)
            self.assertTrue(source[location][int(column) - 1:].startswith(call))

    def test_cli_merges_identical_warnings_only_after_losing_positions(self):
        duplicate = [line.replace("4:8", "7:1").replace("decision 2", "decision 3")
                     for line in self.lines[1:3]]
        summary = self.summary.replace("calls=2", "calls=3").replace("indexed=1", "indexed=2")
        before = [*self.lines[:-1], *duplicate, summary]
        after = [line.split(": ", 1)[1] for line in before[:-2]] + [summary]
        with self.assertRaises(ValueError):
            diagnostic_contract("missing_positions", before, [*after, self.warning])
        self.assertEqual(diagnostic_contract("missing_positions", before, after), 2)

    def test_public_diagnostic_changes_keep_source_coordinates_and_multiplicity(self):
        message = "i: File.kt:25:6 Reflekt REPORT: memberProperties (indexed operation may require JVM fallback)"
        moved = message.replace("25:6", "25:16")
        delta = messages_delta(message + "\n" + message, message + "\n" + moved)
        self.assertEqual([row[:4] for row in delta["added"]], [("File.kt", 25, 16, "memberProperties")])
        self.assertEqual([row[:4] for row in delta["missing"]], [("File.kt", 25, 6, "memberProperties")])
        self.assertEqual(messages_delta(message + "\n" + moved, moved + "\n" + message), dict(added=[], missing=[]))
        with self.assertRaises(ValueError):
            messages_delta(message, moved.replace("25:16", "unlocated"))

    def test_ordinary_compiler_failures_are_not_source_diagnostics(self):
        message = portable_errors()[0]
        self.assertEqual(compiler_failure(message), "source_diagnostic")
        self.assertEqual(compiler_failure("error: reflekt runtime mismatch"), "plugin_diagnostic")
        self.assertEqual(compiler_failure("error: the compiler plugin generated invalid IR"), "invalid_ir")
        self.assertEqual(compiler_failure(message + "\nCaused by: java.lang.NullPointerException"), "compiler_crash")
        self.assertEqual(compiler_failure("error: Kotlin source missing"), "unclassified")


if __name__ == "__main__":
    unittest.main()
