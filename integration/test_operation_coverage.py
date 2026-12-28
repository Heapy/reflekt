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
    def test_ic_requires_two_iterations_for_each_consumer_including_originals(self):
        from operation_coverage import MODULES, check_ic
        parts = [
            f"Task ':{module}:compileKotlin' finished in 1.0 s\n"
            "Incremental compilation completed\nTotal compiler iteration: 2\n"
            f"{module.removesuffix('Original').title()}Operations.kt <- dirty member specimen#EPOCH\n"
            for module in MODULES
        ]
        report = "".join(parts)
        check_ic(report)
        for bad in (report + parts[0], "".join(parts[1:]), report.replace("iteration: 2", "iteration: 1", 1),
                    report.replace("iteration: 2", "iteration: 3", 1), report.replace("specimen#EPOCH", "unrelated")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                check_ic(bad)

    def test_interleaved_module_output_keeps_independent_ordinals_and_summary_counts(self):
        files = {"One.kt": {4: CONTEXT}, "Two.kt": {5: UNKNOWN}}
        first = ("i: Reflekt compilation report: calls=2 constants=0 direct=0 standard=1 indexed=1 fallback=0 unsupported=0 "
                 "supportedCoverage=100.0%")
        second = ("i: Reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=0 fallback=0 unsupported=1 "
                  "supportedCoverage=0.0%")
        tail = f"i: file:///src/One.kt:4:22 Reflekt decision 2 {CONTEXT} Indexed risk=true"
        log = "\n".join([
            first, f"i: file:///src/One.kt:3:7 Reflekt decision 1 {CONTEXT} Standard risk=false",
            second, f"i: file:///src/Two.kt:5:4 Reflekt decision 1 {UNKNOWN} Unsupported risk=true",
            "i: file:///src/Two.kt:5:4 Reflekt REPORT: annotations (unsupported operation requires JVM reflection)",
            tail, "i: file:///src/One.kt:4:22 Reflekt REPORT: contextParameters (indexed operation may require JVM fallback)",
        ])
        self.assertEqual(set(verify_report(log, files, REGISTRY)), set(REGISTRY))
        empty = ("i: Reflekt compilation report: calls=0 constants=0 direct=0 standard=0 indexed=0 fallback=0 unsupported=0 "
                 "supportedCoverage=n/a\n")
        verify_report(empty * len(files) + log, files, REGISTRY, incremental=True)
        for extra in ("", empty, empty * 3, empty * 2 + first + "\n", empty + empty.replace("n/a", "0.0%")):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                verify_report(extra + log, files, REGISTRY, incremental=True)
        for bad in (empty + log, log.replace(tail, ""), log + "\n" + tail, log.replace(second, first),
                    log.replace("decision 2 ", "decision 3 "), log.replace("file:///src/One.kt:4", "file:///other/One.kt:4"),
                    log.replace("standard=1 indexed=1", "standard=0 indexed=2"),
                    log.replace("calls=2", "calls=1"), log.replace("100.0%", "99.9%")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                verify_report(bad, files, REGISTRY)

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
        log = ("i: Reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 "
               "supportedCoverage=100.0%\n"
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
                   "strict.log", "matrix.json", "clean-lite.bytecode", "incremental-report.txt",
                   "generated-links/clean/kotlin/specimen/Old.class")
            for name in (*old, ".gradle/marker", "notes.md"):
                (root / name).parent.mkdir(exist_ok=True, parents=True)
                (root / name).touch()
            reset_evidence(root)
            self.assertFalse(any((root / name).exists() for name in old))
            self.assertTrue((root / ".gradle/marker").is_file())
            self.assertTrue((root / "notes.md").is_file())

    def test_link_evidence_survives_strict_removing_the_module_outputs(self):
        from operation_coverage import save_links
        with tempfile.TemporaryDirectory() as test:
            root = Path(test)
            for tag in ("clean", "without_DIRECT_INVOCATION"):
                for module in ("kotlin", "lite", "dsl"):
                    source = root / module / "build/classes/kotlin/main/specimen"
                    source.mkdir(parents=True, exist_ok=True)
                    (source / "ReflektIndex_1.class").write_bytes(tag.encode())
                    (source / "OperationsKt.class").write_bytes(module.encode())
                save_links(root, tag)
            for module in ("kotlin", "lite", "dsl"):
                for file in (root / module / "build").rglob("*.class"):
                    file.unlink()
                for tag in ("clean", "without_DIRECT_INVOCATION"):
                    target = root / "generated-links" / tag / module / "specimen"
                    self.assertEqual(tag.encode(), (target / "ReflektIndex_1.class").read_bytes())
                    self.assertEqual(module.encode(), (target / "OperationsKt.class").read_bytes())
            with self.assertRaises((ValueError, FileNotFoundError)):
                save_links(root, "incremental")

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

    def test_silent_double_receiver_is_a_failure_on_the_corresponding_axis(self):
        from operation_evidence import ProbeFailure, mark_failed
        rows = matrix(REGISTRY)
        name = test_id(CONTEXT)
        for negative, axis in (("true", "negative"), ("false", "positive")):
            with self.assertRaises(ProbeFailure) as result:
                observations(f"sample|{name}|{negative}|23|2|RECEIVER", 23, {name})
            mark_failed(rows, result.exception)
            self.assertEqual("failed", rows[CONTEXT]["cells"][axis]["status"])
            self.assertIn("count", rows[CONTEXT]["cells"][axis]["evidence"])
        self.assertEqual("missing", rows[UNKNOWN]["cells"]["negative"]["status"])

    def test_disabled_controls_cannot_change_eligibility_diagnostics_or_results(self):
        from operation_evidence import ProbeFailure, same_control
        name = test_id(CONTEXT)
        clean = (("KotlinOperations.kt:5:13 Indexed", "risk"), "[label]")
        same_control(name, "disabled", clean, clean)
        for other in [(("KotlinOperations.kt:5:13 Unsupported", "risk"), "[label]"),
                      ((clean[0][0], None), "[label]"), (clean[0], "[]")]:
            with self.subTest(other=other), self.assertRaisesRegex(ProbeFailure, "without_DIRECT_INVOCATION"):
                same_control(name, "without_DIRECT_INVOCATION", clean, other)

    def test_stale_outputs_cannot_claim_a_disabled_control(self):
        from operation_coverage import disabled_options
        self.assertEqual([], disabled_options("initial"))
        self.assertEqual(["MEMBER_LOOKUP_FUSION"], disabled_options("without_MEMBER_LOOKUP_FUSION"))
        self.assertGreater(len(disabled_options("disabled")), 1)
        with self.assertRaisesRegex(ValueError, "Unrecognized"):
            disabled_options("without_REMOVED_PASS")

    def test_control_history_records_only_enabled_passes_and_real_recompilations(self):
        from operation_coverage import stage, verify_control
        change = "Value of input property 'pluginOptions.$1.asTaskInputArgs' has changed for task "
        sources = [change + f"':{module}:compileKotlin'" for module in ("dsl", "lite", "kotlin")]
        verify_control("\n".join(sources))
        for bad in (sources[1:], sources + sources, [s.replace("pluginOptions", "sources") for s in sources]):
            with self.assertRaises(ValueError):
                verify_control("\n".join(bad))
        self.assertEqual([], stage("disabled", 23)["passes"])
        self.assertIn("DIRECT_INVOCATION", stage("baseline", 11)["passes"])
        trial = stage("without_DIRECT_INVOCATION", 23)
        self.assertNotIn("DIRECT_INVOCATION", trial["passes"])
        self.assertEqual(23, trial["EPOCH"])
