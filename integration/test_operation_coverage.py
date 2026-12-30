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
        from operation_evidence import ProbeFailure
        missing = "\n".join(line for line in log.splitlines() if "REPORT: annotations" not in line)
        with self.assertRaises(ProbeFailure) as result:
            verify_report(missing, files, REGISTRY)
        self.assertEqual((test_id(UNKNOWN), "diagnostic"), (result.exception.identity, result.exception.axis))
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
            header = "kotlin\toperation\ttypes\tpath\ttarget\tmodifier\n"
            line = f"2.4.21\t{CONTEXT}\tsignature\tRuntime\tindexedContextParameters\t0\n"
            table.write_text(header + line)
            self.assertEqual("0", inventory(table, "2.4.21")[CONTEXT]["modifier"])
            with self.assertRaisesRegex(ValueError, "wrong-version"):
                inventory(table, "2.5.0")
            for bad in (line * 2, line.replace("\t0\n", "\n"), line.replace("\t0\n", "\tsomething\n"),
                        line.replace("signature", "")):
                table.write_text(header + bad)
                with self.subTest(bad=bad), self.assertRaises(ValueError):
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

    def test_tabulated_capability_must_show_the_registered_api_signature_and_version(self):
        from operation_evidence import check_table
        current = {CONTEXT: dict(REGISTRY[CONTEXT], kotlin="2.4.21")}
        page = (f'<tr data-operation="{CONTEXT}"><td>Kotlin</td><td><code>KCallable.contextParameters</code>'
                '</td><td>Runtime</td></tr>')
        check_table(page, current)
        for altered in (page.replace(">Kotlin<", ">Lite<"), page.replace("KCallable.context", "KType.context"),
                        page.replace(".contextParameters", ".valueParameters"), page.replace("Runtime", "Runtime · Kotlin 2.5+"),
                        page + page.replace("Runtime", "Platform"), page + page.replace(CONTEXT, UNKNOWN)):
            with self.subTest(altered=altered), self.assertRaises(ValueError):
                check_table(altered, current)

        later = (f'<tr data-operation="{UNKNOWN}"><td>Kotlin</td><td><code>KAnnotatedElement.annotations</code>'
                 '</td><td>Platform · Kotlin 2.5+</td></tr>')
        check_table(page + later, current, REGISTRY)
        with self.assertRaises(ValueError):
            check_table(page + later.replace(" · Kotlin 2.5+", ""), current, REGISTRY)

    def test_matrix_requires_the_registered_metadata_and_applicability_for_each_result(self):
        def complete():
            rows = matrix(REGISTRY)
            for row in rows.values():
                for axis, result in row["cells"].items():
                    if result["status"] == "missing":
                        row["cells"][axis] = cell("passed", row["id"])
            return rows

        no_gaps(complete(), REGISTRY)
        for field, altered in (("kotlin", "2.4.21"), ("operation", UNKNOWN), ("target", "other"),
                               ("types", "different"), ("path", "Platform")):
            rows = complete()
            rows[CONTEXT][field] = altered
            with self.subTest(field=field), self.assertRaises(ValueError):
                no_gaps(rows, REGISTRY)
        rows = complete()
        rows[UNKNOWN]["cells"]["positive"] = cell("passed", "fake")
        with self.assertRaises(ValueError):
            no_gaps(rows, REGISTRY)

    def test_later_mismatch_invalidates_differential_result_without_changing_dsl_exemptions(self):
        from operation_evidence import compare_sample
        dsl = "DSL|io.heapy.reflekt.Reflekt|io.heapy.reflekt.Reflekt|FUNCTION|types|0||kotlin.collections.List|false"
        rows = matrix({**REGISTRY, dsl: dict(operation=dsl, path="Catalog")})
        for key in (CONTEXT, dsl):
            row = rows[key]
            expected = "[label]" if key == CONTEXT else "true"
            compare_sample(row, "baseline", expected, expected)
            before = row["cells"]["differential"]
            self.assertEqual("passed" if key == CONTEXT else "inapplicable", before["status"])
            with self.assertRaisesRegex(ValueError, "incremental"):
                compare_sample(row, "incremental", "wrong", expected)
            self.assertEqual("failed", row["cells"]["positive"]["status"])
            if key == CONTEXT:
                self.assertEqual("failed", row["cells"]["differential"]["status"])
                self.assertIn("incremental", row["cells"]["differential"]["evidence"])
            else:
                self.assertEqual(before, row["cells"]["differential"])

    def test_current_failure_cannot_leave_preceding_success_in_a_cell(self):
        from operation_evidence import ProbeFailure, mark_failed
        rows = matrix(REGISTRY)
        name = test_id(CONTEXT)
        rows[CONTEXT]["cells"]["negative"] = cell("passed", "older stage")
        with self.assertRaises(ProbeFailure) as result:
            observations(f"sample|{name}|false|23|1|[label]", 23, {name})
        mark_failed(rows, result.exception)
        self.assertEqual("failed", rows[CONTEXT]["cells"]["negative"]["status"])

    def test_invalid_operation_inventory_invalidates_previous_matrix_before_assembly(self):
        import operation_coverage
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as test:
            root = Path(test)
            old = root / "build/operations-2.5.0/matrix.json"
            old.parent.mkdir(parents=True)
            old.write_text("obsolete")
            with patch.object(operation_coverage, "ROOT", root), patch("sys.argv", ["check", "--kotlin", "2.5.0"]):
                with self.assertRaises(FileNotFoundError):
                    operation_coverage.main()
            self.assertFalse(old.exists())

    def test_original_accessor_and_wrong_helper_fail_bytecode_check(self):
        call = "30: invokestatic  #715  // Method "
        desc = ":(Lkotlin/reflect/KCallable;)Ljava/util/List;"
        correct = call + "io/heapy/reflekt/runtime/CallableAdaptersKt.indexedContextParameters" + desc
        original = call + "kotlin/reflect/full/KCallables.getContextParameters" + desc
        bytecode_check(REGISTRY[CONTEXT], correct, original)
        for code in (original, correct.replace("Context", "Value"), "",
                     correct.replace("Parameters:", "Parameters2:"), correct.replace("invokestatic", "ldc"),
                     correct + "\n" + original,
                     correct.replace("Context", "Value") + "\n" + correct.replace("io/heapy/reflekt", "foreign")):
            with self.subTest(code=code), self.assertRaises(ValueError):
                bytecode_check(REGISTRY[CONTEXT], code, original)

    def test_adapter_invocation_preserves_the_original_descriptor(self):
        original = ("24: invokeinterface #52,  1 // InterfaceMethod "
                    "kotlin/reflect/KAnnotatedElement.getAnnotations:()Ljava/util/List;")
        bytecode_check(REGISTRY[UNKNOWN], original, original)
        for forged in (original.replace("invokeinterface", "ldc"), original+"X",
                       original.replace("getAnnotations", "getAnnotations2"), original.replace("List", "Set")):
            with self.subTest(forged=forged), self.assertRaises(ValueError):
                bytecode_check(REGISTRY[UNKNOWN], forged, original)

    def test_shared_class_helpers_require_the_specific_selector_from_the_registry(self):
        key = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|{}|0||{}|false"
        owners = "io/heapy/reflekt/runtime/ClassOperationsKt.indexedClass"
        call = "27: invokestatic #307 // Method " + owners
        flag = "24: sipush 333\n" + call + "Flag:(Lkotlin/reflect/KClass;I)Z"
        spec = dict(operation=key.format("isOpen", "kotlin.Boolean"), path="Literal or index", target="IS_OPEN", modifier="333")
        original = "24: invokeinterface #47,  1 // InterfaceMethod kotlin/reflect/KClass.isOpen:()Z"
        bytecode_check(spec, flag, original)
        for forged in (flag.replace("333", "334"), flag.replace("Flag:", "Value:"), flag + "\n" + original):
            with self.subTest(forged=forged), self.assertRaises(ValueError):
                bytecode_check(spec, forged, original)
        selector = "io/heapy/reflekt/model/ClassOperation"
        value = (f"24: getstatic #306 // Field {selector}.MEMBERS:L{selector};\n" + call
                 + f"Value:(Lkotlin/reflect/KClass;L{selector};)Ljava/lang/Object;")
        spec = dict(operation=key.format("members", "kotlin.collections.Collection"), path="Literal or index",
                    target="MEMBERS", modifier="0")
        original = "24: invokeinterface #47,  1 // InterfaceMethod kotlin/reflect/KClass.getMembers:()Ljava/util/Collection;"
        bytecode_check(spec, value, original)
        for forged in (value.replace("MEMBERS", "DECLARED_MEMBERS"), value.replace("getstatic", "ldc")):
            with self.subTest(forged=forged), self.assertRaises(ValueError):
                bytecode_check(spec, forged, original)

    def test_executing_method_carries_its_own_test_id(self):
        code, cases = generate("KOTLIN", REGISTRY, "2.5.0")
        for line, key in cases.items():
            name = test_id(key)
            self.assertIn(f'observe(input, "{name}", EPOCH)', code.splitlines()[line - 1])
            if REGISTRY[key]["path"] != "Platform":
                self.assertEqual(1, code.count(f'runSample("{name}", ::{name})'))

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
                   "incremental-inventory.txt", "clean-inventory.txt",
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

    def test_unchanged_calls_do_not_hide_provider_invoker_or_linker_drift(self):
        from operation_coverage import compare_outputs, failure_traces, save_links
        from operation_evidence import ProbeFailure, mark_failed
        classes = "classes/kotlin/main/specimen/"
        provider = classes + "ReflektIndex_" + "1" * 24 + ".class"
        service = "reflekt/main/META-INF/services/io.heapy.reflekt.index.ReflektIndex"
        directory = "reflekt/main/specimen/Linked.class"
        for edit, changed in (("stale", provider), ("body", provider), ("missing", classes + "Call$1.class"),
                              ("service", service), ("directory", directory), ("equal", None)):
            with self.subTest(edit=edit), tempfile.TemporaryDirectory() as test:
                root = Path(test)
                for tag in ("incremental", "clean"):
                    for module in ("kotlin", "lite", "dsl"):
                        for name in (classes + "OperationsKt.class", provider, classes + "Call$1.class", service, directory):
                            file = root / module / "build" / name
                            file.parent.mkdir(parents=True, exist_ok=True)
                            if module == "kotlin" and name == changed:
                                if (edit == "stale" and tag == "clean") or (edit == "missing" and tag == "incremental"):
                                    file.unlink(missing_ok=True)
                                    continue
                                file.write_text(tag)
                            else:
                                file.write_text(name)
                    save_links(root, tag)
                if changed is None:
                    compare_outputs(root)
                    continue
                with self.assertRaises(ProbeFailure) as result:
                    compare_outputs(root)
                rows = matrix(REGISTRY)
                mark_failed(rows, result.exception)
                for row in rows.values():
                    self.assertEqual("failed", row["cells"]["incremental"]["status"])
                _, details = failure_traces(root, result.exception)
                self.assertIn(changed, details)
                for tag in ("incremental", "clean"):
                    self.assertIn(f"{tag}-inventory.txt", details)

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
