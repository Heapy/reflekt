from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_mutation.plan import VERSIONS
from compiler_survivors import classify, report_changes, report_fields, report_hint, summarize
from test_compiler_profile_grade import run


class SurvivorTest(unittest.TestCase):
    def test_public_deltas_ignore_private_routes_and_moving_build_roots(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / "Program.log"
            summary = ("info: reflekt compilation report: calls=3 constants=0 direct=1 standard=0 "
                       "indexed=2 fallback=0 unsupported=0 supportedCoverage=100.0%\n")
            warning = "/work/Program.kt:2:5: info: reflekt REPORT: members (indexed operation may require JVM fallback)\n"
            path.write_text(summary + warning * 2)
            old = report_fields(root)
            path.write_text(summary + warning.replace("/work/", "C:\\tmp\\") * 2 + "info: unrelated trace\n")
            self.assertFalse(report_changes(old, report_fields(root)))
            path.write_text(summary.replace("direct=1", "direct=0").replace("indexed=2", "indexed=3") + warning * 2)
            change = report_changes(old, report_fields(root))
            self.assertEqual(report_hint(dict.fromkeys(VERSIONS, change)), "breakdown_only")
            path.write_text(summary + warning)
            change = report_changes(old, report_fields(root))
            self.assertEqual(len(change["warnings"]["removed"]), 1)
            self.assertEqual(report_hint(dict.fromkeys(VERSIONS, change)), "calls_or_warnings")
            self.assertEqual(report_hint(dict(zip(VERSIONS, [change, {}]))), "target_difference")
            self.assertIsNone(report_hint(dict.fromkeys(VERSIONS, {})))

    def test_deduplicate_report_hints_without_reclassifying_survivors(self):
        plan, rows, results, _ = run(1, 0)
        plan["sites"][0].update(area="generation", descriptor="()I")
        rows[0].update(credit=None, availability="exhausted", observations=results["0000"])
        change = {"calls": {"removed": [("Program", "2")], "added": [("Program", "1")]}}
        result = summarize(plan, rows, lambda r, p: [], lambda r, p: dict.fromkeys(VERSIONS, change))
        self.assertEqual(result["report_hints"], {"calls_or_warnings": 1})
        self.assertEqual(len(result["sites"][0]["report_deltas"]), 2)
        self.assertEqual((result["uncredited"], result["frozen_ceiling"]), (1, 0))

    def test_grouping_deduplicates_sites_and_reopens_inconclusive_exhaustion(self):
        plan, rows, results, _ = run(6, 1, ["selectors", "enums"])
        for site, row in zip(plan["sites"], rows, strict=True):
            site.update(area="generation", descriptor="()I")
            row.update(credit=None, availability="exhausted", observations=results[row["id"]])
        rows[0].update(credit={"profile": "selectors"}, availability="credited")
        rows[2]["observations"]["selectors"]["status"] = "report_error"
        rows[3].update(availability="blocked")
        rows[3]["observations"]["selectors"]["status"] = "timed_out"
        rows[4].update(availability="one_version", paired=[], observations={})
        rows[5].update(availability="untried", paired=["selectors", "enums", "hidden"])
        plan["sites"][1]["targets"][VERSIONS[1]]["path"] = "Other.kt"
        changes = {("0001", "selectors"): VERSIONS, ("0001", "enums"): VERSIONS,
                   ("0002", "enums"): VERSIONS[:1]}
        result = summarize(plan, rows, lambda r, p: changes.get((r["id"], p), []))
        self.assertEqual((result["denominator"], result["uncredited"], result["paired"]), (6, 5, 5))
        self.assertEqual((result["frozen_ceiling"], result["clean_only_ceiling"]), (3, 4))
        self.assertEqual(result["artifacts"], dict(both_changed=1, one_changed=1, unchanged=2, no_survival=1))
        self.assertEqual(result["trials"]["survived"], 6)
        self.assertEqual(result["outcomes"]["survived"], 4)
        self.assertEqual(result["remaining_pairs"], 1)
        self.assertEqual(result["sites"][-1]["remaining"], ["hidden"])
        for counts in result["groups"].values():
            self.assertEqual(sum(group["sites"] for group in counts.values()), 5)
        with self.assertRaises(ValueError):
            summarize(plan, rows[:-1], None)

    def test_different_one_sided_changes_do_not_make_a_pair(self):
        _, rows, results, _ = run(1, 0)
        row = dict(rows[0], observations=results["0000"], availability="untried")
        targets = {"selectors": VERSIONS[:1], "enums": VERSIONS[1:]}
        entry = classify(row, lambda _, profile: targets[profile])
        self.assertEqual(entry["artifacts"], "one_changed")
        self.assertEqual(entry["changed_targets"], targets)
