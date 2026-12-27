from unittest import TestCase

from mode_diagnostics import compare_modes


KEY = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|isFinal|0||kotlin.Boolean|false"
TRACE = f"""i: file:///some path/src.kt:12:34 Reflekt decision 1 {KEY} Indexed risk=true
i: file:///some path/src.kt:14:2 Reflekt decision 2 {KEY} Constant risk=false
i: Reflekt compilation report: calls=2 constants=1 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%
"""
REPORT = "i: file:///some path/src.kt:12:34 Reflekt REPORT: isFinal (indexed operation may require JVM fallback)\n"
STRICT = REPORT.replace("i: ", "e: ").replace("REPORT", "STRICT")


class ModeDiagnosticsTest(TestCase):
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
