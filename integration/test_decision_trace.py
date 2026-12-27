from unittest import TestCase

from decision_trace import read_trace

KEY = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|isFinal|0||kotlin.Boolean|false"
LOG = f"""i: file:///some path/src.kt:12:34 Reflekt decision 2 {KEY} Indexed risk=true
i: file:///some path/src.kt:14:2 Reflekt decision 1 {KEY} Constant risk=false
i: Reflekt compilation report: calls=2 constants=1 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%
"""


class DecisionTraceTest(TestCase):
    def test_orders_by_visitation_even_if_diagnostics_are_grouped_by_location(self):
        decisions = read_trace(LOG)
        self.assertEqual([(d.line, d.column, d.route, d.risk) for d in decisions],
                         [(14, 2, "Constant", False), (12, 34, "Indexed", True)])
        self.assertEqual({("src.kt", KEY)}, {(d.file, d.operation) for d in decisions})

    def test_rejects_lost_duplicated_malformed_or_reclassified_decisions(self):
        for log in ("", LOG + LOG, LOG.split("\n", 1)[1], LOG.replace("decision 2", "decision 1"),
                    LOG.replace("decision 1", "decision 3"), LOG.replace(KEY, "isFinal"),
                    LOG.replace("Indexed", "Direct"), LOG.replace("Indexed", "Missing"),
                    LOG.replace("risk=false", "risk=null"), LOG.replace("calls=2", "calls=1")):
            with self.subTest(log=log), self.assertRaises(ValueError):
                read_trace(log)
