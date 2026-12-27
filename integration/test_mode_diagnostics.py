from pathlib import Path
import subprocess
import sys
import tempfile
from unittest import TestCase

from mode_diagnostics import compare_modes, verify_query


KEY = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|isFinal|0||kotlin.Boolean|false"
TRACE = f"""i: file:///some path/src.kt:12:34 Reflekt decision 1 {KEY} Indexed risk=true
i: file:///some path/src.kt:14:2 Reflekt decision 2 {KEY} Constant risk=false
i: Reflekt compilation report: calls=2 constants=1 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%
"""
REPORT = "i: file:///some path/src.kt:12:34 Reflekt REPORT: isFinal (indexed operation may require JVM fallback)\n"
STRICT = REPORT.replace("i: ", "e: ").replace("REPORT", "STRICT")


class ModeDiagnosticsTest(TestCase):
    def test_strict_lite_diagnostics_cannot_omit_a_reference_with_the_same_name(self):
        key = "LITE|kotlinx.reflect.lite.KClass|kotlinx.reflect.lite.KClass|GET|isData|0||kotlin.Boolean|false"
        trace = TRACE.replace(KEY, key).replace("Constant risk=false", "Indexed risk=true")
        trace = trace.replace("constants=1", "constants=0").replace("indexed=1", "indexed=2")
        first = REPORT.replace("isFinal", "isData")
        second = first.replace("12:34", "14:2")
        with tempfile.TemporaryDirectory() as work:
            report, strict = (Path(work) / f"lite-{name}.log" for name in ("true", "strict"))
            report.write_text((trace + first + second).replace("src.kt", "ReferenceRoutes.kt"))
            command = [sys.executable, Path(__file__).with_name("mode_diagnostics.py"), report, "--strict", strict]
            for rows in (first + second, first, second):
                strict.write_text(rows.replace("i: ", "e: ").replace("REPORT", "STRICT")
                                  .replace("src.kt", "ReferenceRoutes.kt"))
                result = subprocess.run(command, capture_output=True, text=True)
                if rows == first + second:
                    self.assertEqual(0, result.returncode, result.stderr)
                else:
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn("STRICT vs REPORT mismatch", result.stderr)

    def test_history_requires_exact_operations_locations_and_reasons(self):
        source = "file:///some path/history/src/main/kotlin/Query.kt"
        row = STRICT.replace("file:///some path/src.kt", source).replace("isFinal", "members")
        verify_query("STRICT", row, ["members:12:34"])
        verify_query("REPORT", REPORT.replace("file:///some path/src.kt", source), ["isFinal:12:34"])
        for bad in (row * 2, row + "e: fatal error", row.replace("Query.kt", "Other.kt"),
                    row.replace("12:34", "12:35"), row.replace("members", "functions"),
                    row.replace("require", "skip"), row.replace("STRICT", "REPORT")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                verify_query("STRICT", bad, ["members:12:34"])

    def test_reflekt_messages_cannot_hide_other_compiler_errors(self):
        for error in ("e: java.lang.IllegalStateException: internal compiler error",
                      "e: file:///some path/src.kt:12:34 Unresolved reference",
                      "e: file:///some path/src.kt:12:34 Backend Internal error: Exception during IR lowering"):
            for report, strict in ((TRACE + REPORT, STRICT + error), (TRACE + REPORT + error, STRICT)):
                with self.subTest(report=report, strict=strict), self.assertRaisesRegex(ValueError, "Unexpected"):
                    compare_modes(report, strict)

    def test_compares_source_diagnostics_and_ignores_gradles_nested_failure_summary(self):
        self.assertEqual(1, compare_modes(TRACE + REPORT, STRICT + "     Reflekt STRICT: isFinal (indexed operation)"))

    def test_order_is_irrelevant_but_equal_file_names_in_distinct_directories_stay_distinct(self):
        trace = TRACE.replace("decision 2", "decision 3").replace("calls=2", "calls=3").replace("indexed=1", "indexed=2")
        trace += f"i: file:///other/src.kt:12:34 Reflekt decision 2 {KEY} Indexed risk=true\n"
        report = trace + REPORT + REPORT.replace("some path", "other")
        self.assertEqual(2, compare_modes(report, STRICT.replace("some path", "other") + STRICT))
        with self.assertRaisesRegex(ValueError, "STRICT vs REPORT"):
            compare_modes(report, STRICT * 2)

    def test_identical_names_and_positions_cannot_hide_a_misplaced_risk_in_both_modes(self):
        with self.assertRaisesRegex(ValueError, "REPORT vs trace"):
            compare_modes(TRACE + REPORT.replace("some path", "other"), STRICT.replace("some path", "other"))

    def test_unknown_backtick_name_survives_trace_separators(self):
        name = "foreign | 20% "
        key = "foreign%20%7C%2020%25%20"
        self.assertEqual(1, compare_modes(TRACE.replace("isFinal", key) + REPORT.replace("isFinal", name),
                                          STRICT.replace("isFinal", name)))
        with self.assertRaises(ValueError):
            compare_modes(TRACE.replace("isFinal", key) + REPORT.replace("isFinal", name.rstrip()),
                          STRICT.replace("isFinal", name.rstrip()))

    def test_rejects_missing_extra_malformed_or_changed_errors(self):
        for result in ("", STRICT * 2, STRICT.replace("e: ", "i: "), STRICT.replace("path", "other"),
                       STRICT.replace(":12:", ":14:"), STRICT.replace(":34 ", ":35 "),
                       STRICT.replace("isFinal", "isOpen"), STRICT.replace("JVM", "Native"),
                       STRICT.replace("STRICT", "REPORT"), STRICT + "e: bad Reflekt STRICT: invalid"):
            with self.subTest(result=result), self.assertRaises(ValueError):
                compare_modes(TRACE + REPORT, result)

    def test_matching_logs_must_still_cover_exactly_the_risky_operations(self):
        for left, right in (("", ""), (REPORT * 2, STRICT * 2),
                            (REPORT.replace("isFinal", "isOpen"), STRICT.replace("isFinal", "isOpen"))):
            with self.subTest(report=left), self.assertRaises(ValueError):
                compare_modes(TRACE + left, right)
