"""A successful replay never turns an unresolved or legacy comparison into a pass."""
import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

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

    def test_repeated_budget_jobs_keep_identically_named_checks_in_their_own_scope(self):
        primary = [reading("met")]
        focused = {scope: primary for scope in BUDGETS[1:]}
        focused["cache-32"] = [reading("missed")]
        second = {"cache-1": primary, "cache-32": [reading("missed")], "handles": [reading("uncertain")]}
        packet = audit.assess(SUITES, False, primary, focused=focused, focused_repeats=second)
        checks = {row["scope"]: row for row in packet["checks"]}
        self.assertEqual({"met": 8, "repeated miss": 1, "disagreement": 1}, packet["counts"])
        self.assertEqual("repeated miss", checks["cache-32"]["state"])
        self.assertEqual("disagreement", checks["handles"]["state"])
        self.assertEqual("met", packet["primary"])
        self.assertFalse(packet["accepted"])
        for scope in BUDGETS:
            self.assertEqual(2 if scope in second else 1, len(checks[scope]["measurements"]))
        for bad in ({"other": primary}, {"all": primary}, {"handles": [reading("met", "ThreadMXBean")]},
                    {"cache-32": []}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                audit.assess(SUITES, False, primary, focused=focused, focused_repeats=bad)
        with self.assertRaises(ValueError):
            audit.assess(SUITES, False, primary, focused_repeats={"cache-32": primary})

    def test_replay_discloses_only_measured_baselines_including_repeated_handles(self):
        rows = [reading("met"), dict(metric="Minimal runtime", unit="KiB", after=215, budget="monitor")]

        def restore(folder, target, suite, run, after):
            return dict(run=run, artifacts=[dict(scope=s, name=s, gatePassed=True) for s in audit.runs.GATED[suite]])

        with tempfile.TemporaryDirectory() as work, patch.object(audit.runs, "restore", restore), \
                patch.object(audit, "paired_budgets", return_value=rows), patch.object(audit, "summaries", return_value=[]):
            root = Path(work)
            output = root / "report"
            audit.replay(root, output, "1"*40, {"all": 10}, repeats=["handles=11"])
            data = json.loads((output / "assessment.json").read_text())
            expected = dict.fromkeys(BUDGETS, audit.ORIGINAL)
            expected["handles"] = audit.HANDLES
            self.assertEqual(expected, data["baselines"])
            self.assertEqual({"met": len(BUDGETS)}, data["counts"])
            summary = (output / "summary.md").read_text()
            self.assertIn(f"`handles` | `{audit.HANDLES}`", summary)
            self.assertIn(f"`{audit.ORIGINAL}`", summary)

            primary = audit.replay(root, output, "1"*40, {"primary": 12})
            self.assertEqual({"all": audit.ORIGINAL}, primary["baselines"])
            self.assertNotIn(audit.HANDLES, (output / "summary.md").read_text())

    def test_offline_repeat_replays_each_receipt_once_and_preserves_every_original_report(self):
        observed = []

        def restore(folder, target, suite, run, after):
            observed.append((folder.name, suite, run))
            artifacts = []
            for scope in audit.runs.GATED[suite]:
                name = f"budgets-{scope}-standard"
                (target / name).mkdir()
                (target / name / "summary.md").write_text(str(run))
                artifacts.append(dict(scope=scope, name=name, gatePassed=True))
            return dict(run=run, artifacts=artifacts)

        size = dict(metric="Minimal runtime", unit="KiB", after=215, budget="monitor")
        with tempfile.TemporaryDirectory() as work, patch.object(audit.runs, "restore", restore), \
                patch.object(audit, "paired_budgets", return_value=[reading("met"), size]):
            root = Path(work)
            output = root / "report"
            data = audit.replay(root, output, "1"*40, {"all": 10}, repeat=11, repeats=["cache=12", "focus=13"])
            self.assertEqual([("all", "all", 10), ("repeat", "primary", 11), ("repeat-cache", "cache", 12),
                              ("repeat-focus", "focus", 13)], observed)
            self.assertFalse(data["accepted"])
            self.assertEqual(6, sum(len(row["measurements"]) == 2 for row in data["checks"]))
            self.assertIn("Independent repeats cover 6 of 10 checks.", (output / "summary.md").read_text())
            for label, run in (("all", 11), ("cache-32", 12), ("focus", 13)):
                self.assertEqual("10", (output / f"budgets-{label}-standard.md").read_text())
                self.assertEqual(str(run), (output / f"repeat-budgets-{label}-standard.md").read_text())
            with self.assertRaises(ValueError):
                audit.replay(root, root / "repeat-cache", "1"*40, {"all": 10}, repeats=["cache=12"])
            data = audit.replay(root, output, "1"*40, {"all": 10}, repeats=["all=14"])
            self.assertEqual([("all", "all", 10), ("repeat-all", "all", 14)], observed[-2:])
            self.assertEqual({"met": len(BUDGETS)}, data["counts"])
            self.assertEqual(len(BUDGETS), len(data["reports"]["repeat-all"]["reports"]))
            self.assertIn("Independent repeats cover 10 of 10 checks.", (output / "summary.md").read_text())
            for label in BUDGETS:
                self.assertEqual("10", (output / f"budgets-{label}-standard.md").read_text())
                self.assertEqual("14", (output / f"repeat-budgets-{label}-standard.md").read_text())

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
