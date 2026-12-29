"""A successful replay never turns an unresolved or legacy comparison into a pass."""
import copy
from pathlib import Path
import tempfile
import unittest

import performance_evidence as audit
from performance_runs import BUDGETS, SUITES


def reading(verdict, source="JMH GC", *, label="reflekt invoke"):
    return dict(metric=label, unit="B/op", budget="+0", source=source, verdict=verdict,
                before=16, after=16, interval=[-1, 1])


class BudgetComparisonTest(unittest.TestCase):
    def test_inconclusive_cases_keep_the_original_budget_and_need_an_independent_run(self):
        rows = [reading("met", "ThreadMXBean"), reading("uncertain"), reading("observed", label="runtime") | dict(budget="monitor")]
        before = copy.deepcopy(rows)
        signed = audit.decisions(rows)
        self.assertEqual(["uncertain"], [r["state"] for r in signed if r["state"] != "met"])
        self.assertEqual("repeat", audit.verdict(signed))
        for repeat in ("met", "uncertain", "missed"):
            with self.subTest(repeat=repeat):
                decision = audit.decisions(rows, [reading(repeat), rows[0], rows[2]])
                self.assertEqual("repeat", audit.verdict(decision))
                self.assertEqual({"+0"}, {row["budget"] for row in decision})
                case, = (r for r in decision if r["source"] == "JMH GC")
                self.assertEqual([rows[1], reading(repeat)], case["measurements"])
        self.assertEqual(before, rows)

    def test_control_drift_never_passes_or_hides_a_comparable_repeat(self):
        drift = reading("incomparable") | dict(reason="Control drift reversed the result")
        alone = audit.assess(SUITES, False, [drift])
        self.assertEqual({"incomparable": 1}, alone["counts"])
        self.assertEqual("repeat", alone["primary"])
        self.assertFalse(alone["accepted"])
        signed = audit.decisions([drift], [reading("met")])
        self.assertEqual("disagreement", signed[0]["state"])
        self.assertEqual("repeat", audit.verdict(signed))
        self.assertEqual(drift, signed[0]["measurements"][0])

    def test_unchanged_method_names_do_not_license_an_engine_unit_or_budget_swap(self):
        base = [reading("met")]
        for alternate in ([], 2*base, [reading("met", "ThreadMXBean")], [reading("met", label="reflektLite invoke")],
                          [dict(base[0], unit="ns/op")], [dict(base[0], budget="5%")], [reading("preview")]):
            with self.subTest(row=alternate), self.assertRaises(ValueError):
                audit.decisions(base, alternate)

    def test_single_miss_is_visible_and_repeated_miss_is_identified_without_pooling_timings(self):
        result = audit.decisions([reading("missed")])
        self.assertEqual("missed", audit.verdict(result))
        another = reading("missed") | dict(before=32, after=48)
        result = audit.decisions([reading("missed")], [another])
        self.assertEqual("repeated miss", result[0]["state"])
        self.assertEqual("missed", audit.verdict(result))
        self.assertEqual("repeat", audit.verdict(audit.decisions([reading("missed")], [reading("met")])))
        self.assertEqual("met", audit.verdict(audit.decisions([reading("met")], [reading("met")])))

    def test_a_partial_or_historical_packet_cannot_receive_a_passing_decision(self):
        rows = [reading("met")]
        focused = dict.fromkeys(BUDGETS[1:], rows)
        for missing in SUITES:
            with self.subTest(missing=missing):
                data = audit.assess(set(SUITES) - {missing}, False, rows if missing != "all" else None, focused=focused)
                self.assertFalse(data["complete"])
                self.assertFalse(data["accepted"])
        data = audit.assess(SUITES, True, rows, focused=focused)
        self.assertFalse(data["complete"])
        self.assertFalse(data["accepted"])
        self.assertTrue(audit.assess(SUITES, False, rows, focused=focused)["accepted"])
        self.assertFalse(audit.assess(SUITES, False, [reading("uncertain")], focused=focused)["accepted"])

    def test_passing_primary_does_not_hide_a_missing_or_failing_focused_workload(self):
        rows = [reading("met")]
        self.assertFalse(audit.assess(SUITES, False, rows)["accepted"])
        for scope in BUDGETS[1:]:
            rest = {k: rows for k in BUDGETS[1:] if k != scope}
            data = audit.assess(SUITES, False, rows, focused=rest)
            self.assertEqual([scope], data["missingScopes"])
            self.assertFalse(data["accepted"])
            for state in ("missed", "incomparable", "uncertain"):
                with self.subTest(scope=scope, state=state):
                    data = audit.assess(SUITES, False, rows, rows, focused={**rest, scope: [reading(state)]})
                    self.assertTrue(data["complete"])
                    self.assertFalse(data["accepted"])
                    self.assertEqual("met", data["primary"])
                    self.assertEqual("missed" if state == "missed" else "repeat", data["budgets"])
                    self.assertEqual(9, data["counts"]["met"])
                    self.assertEqual(1, data["counts"][state])
                    failed, = (r for r in data["checks"] if r["state"] != "met")
                    self.assertEqual(scope, failed["scope"])
                    self.assertEqual(1, len(failed["measurements"]))
        for broken in ({"other": rows}, {"focus": []}, {"all": rows}):
            with self.assertRaises(ValueError):
                audit.assess(SUITES, False, rows, focused=broken)

    def test_invalid_replay_removes_a_previous_decision_without_overwriting_its_inputs(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            report = folder / "result"
            report.mkdir()
            for name in ("assessment.json", "summary.md"):
                (report / name).write_text("stale")
            with self.assertRaises(FileNotFoundError):
                audit.replay(folder, report, "1"*40, {"dex": 123})
            self.assertFalse((report / "assessment.json").exists())
            self.assertFalse((report / "summary.md").exists())
            with self.assertRaises(ValueError):
                audit.replay(folder, folder, "1"*40, {"dex": 123})
