from contextlib import redirect_stderr
from copy import deepcopy
from hashlib import sha256
from io import StringIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from compiler_mutation.plan import VERSIONS, digest
from compiler_observability import map_sites
from compiler_route_review import main, read_campaign, read_review, review
from test_compiler_profile_routes import population


def trial(row, profile, *, credited=True):
    key, changes = "application", ["test|before", "test|after"]
    if profile == "suite":
        key, changes = "member.name/true", ["1|0|old", "1|0|new"]
    row["observations"][profile] = dict(status="value_change", witnesses={key: changes})
    if credited:
        row["credit"] = dict(profile=profile, witness="application")


class RouteReviewTest(unittest.TestCase):
    def setUp(self):
        self.plan = population("abc")
        for site in self.plan["sites"]:
            site["method"] = "enumOperation"
            for target in site["targets"].values():
                target["path"] = "ReflectionRecognizer.kt"

    def ledger(self, *names):
        hits = {p: {v: [0, 1, 2] for v in VERSIONS} for p in names}
        if "enums" in names:
            hits["enums"][VERSIONS[-1]].remove(1)
        return [dict(row, slot=i, observations={}, credit=None)
                for i, row in enumerate(map_sites(self.plan, hits))]

    def test_only_displaces_last_witness_and_never_uses_outcomes_to_choose(self):
        baseline, added = self.ledger("suite", "foreign"), self.ledger("enums")
        for row in baseline:
            trial(row, "foreign")
        trial(added[2], "enums")
        added[0]["observations"]["enums"] = dict(status="compiler_error")
        report = review(self.plan, [baseline, added], 2)
        self.assertEqual(report["denominator"], 3)
        self.assertEqual(report["witnessed_sites"], 3)
        self.assertNotIn("score", report)
        row, = report["displaced"]
        self.assertEqual((row["id"], row["witnesses"]), ("a", ["foreign"]))
        self.assertEqual(row["planned"], ["enums", "suite"])
        self.assertEqual(row["observed"], {"suite": [], "enums": ["compiler_error"]})
        self.assertEqual(review(self.plan, [added, baseline], 3)["displaced"], [])
        trial(added[0], "enums")
        self.assertEqual(review(self.plan, [added, baseline], 2)["displaced"], [])

    def test_suite_and_noncredit_changes_use_original_replay_decisions(self):
        before, after = self.ledger("suite"), self.ledger("enums")
        trial(before[0], "suite")
        trial(after[0], "enums", credited=False)
        report = review(self.plan, [before, after], 1)
        self.assertEqual(report["displaced"][0]["witnesses"], ["suite"])
        self.assertEqual(review(self.plan, [before, after], 2)["displaced"], [])
        before[0]["observations"]["suite"]["witnesses"] = {
            "method.targetFailure/false": ["0|0|original", "0|0|exception"]}
        with self.assertRaisesRegex(ValueError, "witness"):
            review(self.plan, [before, after], 1)

    def test_records_changed_observers_but_rejects_conflicting_hits(self):
        before = self.ledger("enums")
        before[0]["observations"]["enums"] = dict(status="harness_error")
        after = deepcopy(before)
        trial(after[0], "enums")
        report = review(self.plan, [before, after, after], 1)
        self.assertEqual(report["mixed"], [dict(id="a", profile="enums",
                                               results=[("harness_error", False), ("value_change", True)])])
        after[1]["profiles"][VERSIONS[0]].clear()
        with self.assertRaisesRegex(ValueError, "Conflicting"):
            review(self.plan, [before, after], 1)

    def test_rejects_unpaired_trials_truncated_inventory_and_invented_credits(self):
        ledger = self.ledger("enums")
        trial(ledger[0], "enums")
        for edit in ("slot", "source", "credit", "private", "unpaired", "subset", "order", "status"):
            bad = deepcopy(ledger)
            with self.subTest(edit=edit), self.assertRaises(ValueError):
                if edit == "slot":
                    bad[1]["slot"] = 2
                elif edit == "source":
                    bad[0]["method"] = "unknown"
                elif edit == "credit":
                    bad[0]["credit"]["profile"] = "foreign"
                elif edit == "private":
                    bad[0]["credit"]["witness"] = "trace"
                    bad[0]["observations"]["enums"]["witnesses"] = {"trace": ["a", "b"]}
                elif edit == "unpaired":
                    trial(bad[1], "enums")
                elif edit == "subset":
                    bad.pop()
                elif edit == "order":
                    bad.reverse()
                else:
                    bad[2]["observations"]["enums"] = dict(status="unknown")
                review(self.plan, [bad], 1)
        with self.assertRaisesRegex(ValueError, "inventory"):
            review(dict(self.plan, population="pilot"), [ledger], 1)

    def test_command_keeps_campaign_and_comparison_archives_separate(self):
        with TemporaryDirectory() as work:
            campaign = ["--campaign", "src", work, "bundle", "plan", "results", "summary"]
            comparison = ["--replay", "report", "sha"]
            archives = ["--archives", work]
            for args in [campaign + comparison, campaign + archives, comparison, archives, campaign]:
                with self.subTest(args=args), redirect_stderr(StringIO()), self.assertRaises(SystemExit) as failure:
                    with patch("sys.argv", ["review", *args, "--out", str(Path(work) / "report")]):
                        main()
                self.assertEqual(failure.exception.code, 2)
            self.assertEqual(list(Path(work).iterdir()), [])

    def test_campaign_requires_full_replay_and_preserves_every_pin(self):
        rows = self.ledger("foreign", "enums")
        trial(rows[0], "foreign")
        with TemporaryDirectory() as work, patch("compiler_route_review.replay", return_value=rows) as verify:
            path = Path(work) / "current-plan.json"
            path.write_text(json.dumps(self.plan))
            args = ("checkout", work, "bundle", digest(self.plan), "results", "summary", 1)
            result = read_campaign(*args)
            verify.assert_called_once_with(digest(self.plan), "checkout", work, "bundle", "results", "summary",
                                           campaign=True)
            self.assertEqual(result["purpose"], "routing-review-no-score")
            self.assertEqual(result["campaign"], dict(bundle="bundle", results="results", summary="summary"))
            self.assertEqual(result["plan"], digest(self.plan))
            self.assertEqual([row["id"] for row in result["displaced"]], ["a"])
            verify.side_effect = ValueError("Incomplete campaign")
            with self.assertRaisesRegex(ValueError, "Incomplete campaign"):
                read_campaign(*args)
            path.write_text(json.dumps(dict(self.plan, population="pilot")))
            with self.assertRaisesRegex(ValueError, "plan differ"):
                read_campaign(*args)

    def test_replay_binds_both_ledgers_in_order_and_the_plan(self):
        with TemporaryDirectory() as work:
            root = Path(work)
            archives = [root / name for name in ("before", "after")]
            pins = {}
            for directory, name in zip(archives, ("foreign", "enums"), strict=True):
                directory.mkdir()
                (directory / "current-plan.json").write_text(json.dumps(self.plan))
                raw = json.dumps(self.ledger(name)).encode()
                (directory / "profile-results.json").write_bytes(raw)
                pins[directory.name] = [dict(results=sha256(raw).hexdigest())]
            report = dict(purpose="paired-pilot-deltas-no-score", plan=digest(self.plan),
                          denominator=3, pilots=pins)
            path = root / "replay.json"
            path.write_text(json.dumps(report))
            pin = sha256(path.read_bytes()).hexdigest()
            self.assertEqual(read_review(path, pin, archives, 4)["replay"], pin)
            for folders in (archives[::-1], archives[:1], archives * 2):
                with self.assertRaises(ValueError):
                    read_review(path, pin, folders, 4)
            with self.assertRaisesRegex(ValueError, "pin"):
                read_review(path, "wrong", archives, 4)
            (archives[0] / "current-plan.json").write_text(json.dumps(population("abc")))
            with self.assertRaisesRegex(ValueError, "plan"):
                read_review(path, pin, archives, 4)
