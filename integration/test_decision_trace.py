from unittest import TestCase

from decision_trace import read_trace, same_sites

KEY = "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|isFinal|0||kotlin.Boolean|false"
LOG = f"""i: file:///some path/src.kt:12:34 Reflekt decision 2 {KEY} Indexed risk=true
i: file:///some path/src.kt:14:2 Reflekt decision 1 {KEY} Constant risk=false
i: Reflekt compilation report: calls=2 constants=1 direct=0 standard=0 indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%
"""


def trace(routes, coverage):
    decisions = [f"i: Probe.kt:{n}:1 Reflekt decision {n} {KEY} {route} risk=false"
                 for n, route in enumerate(routes, 1)]
    unsupported = routes.count("Unsupported") + routes.count("Invalid")
    summary = (f"i: Reflekt compilation report: calls={len(routes)} constants={routes.count('Constant')} "
               f"direct={routes.count('Direct')} standard={routes.count('Standard')} indexed={routes.count('Indexed')} "
               f"fallback={routes.count('Fallback')} unsupported={unsupported} supportedCoverage={coverage}")
    return "\n".join([*decisions, summary])


class DecisionTraceTest(TestCase):
    def test_sites_keep_positions_overloads_and_multiplicity_but_can_change_routes(self):
        rows = read_trace(LOG)
        changed = LOG.replace("Constant", "Direct").replace("constants=1 direct=0", "constants=0 direct=1")
        same_sites(rows, list(reversed(read_trace(changed))))
        for mutation in (LOG.replace(":14:2 ", ":12:34 "), LOG.replace("src.kt", "other/src.kt"),
                         LOG.replace(":12:34 ", ":12:33 "), LOG.replace("|isFinal|", "|isData|"),
                         LOG.replace("risk=false", "risk=true")):
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                same_sites(rows, read_trace(mutation))
        with self.assertRaises(ValueError):
            same_sites([], [])
        with self.assertRaises(ValueError):
            same_sites(rows, rows + rows[:1])

    def test_orders_by_visitation_even_if_diagnostics_are_grouped_by_location(self):
        decisions = read_trace(LOG)
        self.assertEqual([(d.line, d.column, d.route, d.risk) for d in decisions],
                         [(14, 2, "Constant", False), (12, 34, "Indexed", True)])
        self.assertEqual({("src.kt", KEY)}, {(d.file, d.operation) for d in decisions})

    def test_coverage_excludes_standard_calls_and_rounds_half_up(self):
        cases = (
            ([], "n/a", "0.0%"),
            (["Standard"], "n/a", "100.0%"),
            (["Fallback", "Unsupported"], "0.0%", "n/a"),
            (["Constant", "Direct", "Indexed", "Standard", "Fallback", "Unsupported", "Invalid"], "50.0%", "42.9%"),
            (["Direct", "Standard", "Unsupported", "Unsupported"], "33.3%", "25.0%"),
            (["Indexed", "Constant", "Fallback"], "66.7%", "66.6%"),
            (["Constant"] + ["Fallback"] * 15, "6.3%", "6.2%"),
        )
        for routes, expected, wrong in cases:
            with self.subTest(routes=routes):
                self.assertEqual(len(read_trace(trace(routes, expected))), len(routes))
                with self.assertRaises(ValueError):
                    read_trace(trace(routes, wrong))

    def test_rejects_absent_partial_or_malformed_coverage(self):
        for suffix in ("", "supportedCoverage=", "supportedCoverage=100%", "supportedCoverage=100.0",
                       "supportedCoverage=NaN%", "supportedCoverage=100.0% extra"):
            with self.subTest(suffix=suffix), self.assertRaises(ValueError):
                read_trace(LOG.replace("supportedCoverage=100.0%", suffix))

    def test_rejects_lost_duplicated_malformed_or_reclassified_decisions(self):
        for log in ("", LOG + LOG, LOG + LOG.replace("supportedCoverage=", ""), LOG.split("\n", 1)[1], LOG.replace("decision 2", "decision 1"),
                    LOG.replace("decision 1", "decision 3"), LOG.replace(KEY, "isFinal"),
                    LOG.replace("Indexed", "Direct"), LOG.replace("Indexed", "Missing"),
                    LOG.replace("risk=false", "risk=null"), LOG.replace("calls=2", "calls=1")):
            with self.subTest(log=log), self.assertRaises(ValueError):
                read_trace(log)
