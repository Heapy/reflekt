import unittest

from compiler_oracle_modes import compare, options
from optimization_matrix import PASSES


REPORT = """info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%
Query.kt:2:8: info: reflekt decision 1 KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|members|0||kotlin.collections.Collection|false Indexed risk=true
Query.kt:2:8: info: reflekt REPORT: members (indexed operation may require JVM fallback)
"""
STRICT = "Query.kt:2:8: error: reflekt STRICT: members (indexed operation may require JVM fallback)\n"


class OracleModesTest(unittest.TestCase):
    def test_strict_requires_exact_source_severity_reason_and_no_other_failure(self):
        self.assertEqual(compare(REPORT, STRICT), 1)
        for log in ("", STRICT * 2, STRICT.replace("members", "constructors"), STRICT.replace("2:8", "2:9"),
                    STRICT.replace("error:", "info:"), STRICT.replace("indexed", "unsupported"),
                    STRICT + "exception: java.lang.IllegalStateException", STRICT + "error: unexpected"):
            with self.subTest(log=log), self.assertRaises(ValueError):
                compare(REPORT, log)
        with self.assertRaises(ValueError):
            compare(REPORT.replace("risk=true", "risk=false"), STRICT)

    def test_toggle_replaces_profile_exclusions_and_preserves_every_other_flag(self):
        prefix = "plugin:io.heapy.reflekt:"
        clean = ["K2", "-P", prefix + "mode=REPORT", "-P", prefix + "indexIncludes=Table", "-classpath", "cp"]
        original = clean[:3] + ["-P", prefix + "disabledOptimizations=QUERY_SPECIALIZATION"] + clean[3:]
        for command in (original, clean):
            self.assertEqual(options(command, False, "REPORT"), clean)
            strict = options(command, True, "STRICT")
            self.assertEqual(strict, ["K2", "-P", prefix + "mode=STRICT", "-P", prefix + "indexIncludes=Table",
                                      "-P", prefix + "disabledOptimizations=" + "|".join(PASSES), "-classpath", "cp"])
