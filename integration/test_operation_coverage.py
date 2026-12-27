from pathlib import Path
import tempfile
import unittest

from operation_examples import generate, inventory, test_id
from operation_evidence import bytecode_check, cell, diagnostic_check, observations, verify_report, matrix, no_gaps

CONTEXT = "KOTLIN|kotlin.reflect.full|kotlin.reflect.KCallable|GET|contextParameters|0||kotlin.collections.List|false"
UNKNOWN = "KOTLIN|kotlin.reflect.KAnnotatedElement|kotlin.reflect.KAnnotatedElement|GET|annotations|0||kotlin.collections.List|false"
REGISTRY = {
    CONTEXT: dict(kotlin="2.5.0", operation=CONTEXT, path="Runtime", target="indexedContextParameters", types="signature"),
    UNKNOWN: dict(kotlin="2.5.0", operation=UNKNOWN, path="Platform", target="-", types="signature"),
}


class CoverageTest(unittest.TestCase):
    def test_examples_are_distinct_at_overload_boundary(self):
        base = "KOTLIN|kotlin.reflect.full|kotlin.reflect.KAnnotatedElement|FUNCTION|findAnnotations|1|"
        keys = [base + argument + "|kotlin.collections.List|false" for argument in ("", "kotlin.reflect.KClass")]
        self.assertNotEqual(test_id(keys[0]), test_id(keys[1]))
        code, cases = generate("KOTLIN", {key: {"path": "Runtime"} for key in keys}, "2.5.0")
        self.assertEqual(list(cases.values()), keys)
        self.assertIn("findAnnotations<Mark>()", code)
        self.assertIn("findAnnotations(Mark::class)", code)

    def test_compiler_inventory_is_version_specific(self):
        with tempfile.TemporaryDirectory() as test:
            table = Path(test) / "operations.tsv"
            line = f"2.4.21\t{CONTEXT}\n"
            table.write_text("kotlin\toperation\n" + line)
            with self.assertRaises(ValueError):
                inventory(table, "2.5.0")
            table.write_text("kotlin\toperation\n" + line * 2)
            with self.assertRaises(ValueError):
                inventory(table, "2.4.21")

    def test_dropped_case_or_unsourced_exemption_blocks_the_gate(self):
        results = matrix(REGISTRY)
        self.assertIn(CONTEXT, results)
        for key in results:
            with self.assertRaisesRegex(ValueError, "missing"):
                no_gaps({key: results[key]}, {key: REGISTRY[key]})
        with self.assertRaises(ValueError):
            no_gaps({}, REGISTRY)
        with self.assertRaises(ValueError):
            cell("inapplicable", "")

    def test_partial_execution_and_double_evaluation_are_not_coverage(self):
        name = test_id(CONTEXT)
        good = f"sample|{name}|false|11|1|[label]\nsample|{name}|true|11|1|RECEIVER\n"
        self.assertEqual(observations(good, 11, {name})[name], "[label]")
        for invalid in [good + good, good.splitlines()[0], good.replace("RECEIVER", "null"),
                        good.replace("|11|", "|12|"), good.replace("|1|", "|2|"), ""]:
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                observations(invalid, 11, {name})

    def test_original_accessor_and_wrong_helper_fail_bytecode_check(self):
        correct = "// Method io/heapy/reflekt/runtime/CallableAdaptersKt.indexedContextParameters:()V"
        bytecode_check(REGISTRY[CONTEXT], correct, "")
        for code in ("// Method kotlin/reflect/full/KCallables.getContextParameters:()V",
                     correct.replace("Context", "Value"), ""):
            with self.assertRaises(ValueError):
                bytecode_check(REGISTRY[CONTEXT], code, "")

    def test_unknown_operation_must_retain_strict_diagnostic(self):
        unsupported = "unsupported operation requires JVM reflection"
        diagnostic_check(REGISTRY[UNKNOWN], "Unsupported", True, unsupported)
        for args in [("Indexed", True, unsupported), ("Unsupported", False, None),
                     ("Unsupported", True, "another reason")]:
            with self.assertRaises(ValueError):
                diagnostic_check(REGISTRY[UNKNOWN], *args)

    def test_trace_does_not_confuse_a_different_overload_on_the_same_line(self):
        log = ("i: Reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 \n"
               f"i: file:///src/Fixture.kt:4:22 Reflekt decision 1 {CONTEXT} Indexed risk=true\n"
               "i: file:///src/Fixture.kt:4:22 Reflekt REPORT: contextParameters (indexed operation may require JVM fallback)\n")
        verify_report(log, {"Fixture.kt": {4: CONTEXT}}, {CONTEXT: REGISTRY[CONTEXT]})
        with self.assertRaises(ValueError):
            verify_report(log.replace("|0||", "|1||"), {"Fixture.kt": {4: CONTEXT}}, {CONTEXT: REGISTRY[CONTEXT]})

    def test_new_attempt_cannot_report_outputs_or_sources_from_previous_build(self):
        from operation_coverage import reset_evidence
        with tempfile.TemporaryDirectory() as test:
            root = Path(test)
            old = ("src/common/Old.kt", "baseline-kotlinOriginal.txt", "clean-lite.txt",
                   "strict.log", "matrix.json", "clean-lite.bytecode", "incremental-report.txt")
            for name in (*old, ".gradle/marker", "notes.md"):
                (root / name).parent.mkdir(exist_ok=True, parents=True)
                (root / name).touch()
            reset_evidence(root)
            self.assertFalse(any((root / name).exists() for name in old))
            self.assertTrue((root / ".gradle/marker").is_file())
            self.assertTrue((root / "notes.md").is_file())

    def test_mismatch_reports_current_traces(self):
        from operation_coverage import failure_traces
        with tempfile.TemporaryDirectory() as test:
            root = Path(test)
            (root / "baseline-kotlinOriginal.txt").write_text("expected")
            (root / "baseline-kotlin.txt").write_text("got")
            (root / "incremental-report.txt").write_text("gradle")
            expected, actual = failure_traces(root, "bad operation")
            self.assertIn("expected", expected)
            self.assertNotIn("got", expected)
            self.assertIn("got", actual)
            self.assertNotIn("gradle", actual)
            self.assertIn("bad operation", actual)
