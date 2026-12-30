from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from compiler_campaign import part_folder
from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, digest
from compiler_survivors import (classify, entries, output_kind, output_reader, report_changes, report_fields,
                                report_hint, report_reader, summarize)
from test_compiler_profile_grade import run


class SurvivorTest(unittest.TestCase):
    def test_artifact_groups_keep_resources_added_removed_and_replaced_classes(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            version = VERSIONS[0]
            old = root / "controls" / version / "suite" / "control"
            new = part_folder(root, 0, 1) / "attempts" / "first" / "suite" / version / "marked"
            (old / "classes").mkdir(parents=True)
            new.mkdir(parents=True)
            before = {"ReflektIndex_01.class": b"old", "Request.class": b"fixed", "ProgramKt$1.class": b"gone"}
            after = {"ReflektIndex_01.class": b"new", "Request.class": b"fixed", "META-INF/services/X": b"added"}
            for name, value in before.items():
                (old / "classes" / name).write_bytes(value)
            with ZipFile(new / "classes.zip", "w") as archive:
                for name, value in after.items():
                    archive.writestr(name, value)
            for folder, files in ((old, before), (new, after)):
                expected = digest({n: sha256(value).hexdigest() for n, value in files.items()})
                save(folder / "receipt.json", {"classes": expected})
                with self.assertRaises(ValueError):
                    entries(folder, "wrong")
            changes = output_reader(root, 1)
            row = dict(id="first", shard=0)
            kinds = ["facade", "index", "resource"]
            self.assertEqual(changes(row, {"suite": [version]}, {}), (kinds, None))
            self.assertEqual(changes(row, {"suite": []}, {}), ([], None))
            self.assertEqual(changes(dict(id="unpaired", shard=None), {}, {}), ([], None))

    def test_paired_output_group_includes_profile_both_outputs_and_public_diagnostics(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            row = dict(id="first", shard=0)
            read = output_reader(root, 1)

            def write(folder, data):
                (folder / "classes").mkdir(parents=True, exist_ok=True)
                (folder / "classes/A.class").write_bytes(data)
                save(folder / "receipt.json", {"artifact": digest({"A.class": sha256(data).hexdigest()})})

            base = part_folder(root, 0, 1) / "attempts/first"
            for name in ("selectors", "enums"):
                for version in VERSIONS:
                    write(root / "controls" / version / name / "control", b"before")
                    write(base / name / version / "marked", b"after")
            targets = {"enums": VERSIONS}
            kinds, key = read(row, targets, {})
            self.assertEqual(kinds, ["other_class"])
            self.assertIsNotNone(key)
            self.assertEqual(key, read(row, {"enums": VERSIONS[::-1]}, {})[1])
            self.assertNotEqual(key, read(row, {"selectors": VERSIONS}, {})[1])
            self.assertNotEqual(key, read(row, targets, {"enums": {"hint": "calls_or_warnings"}})[1])
            write(base / "enums" / VERSIONS[1] / "marked", b"different")
            self.assertNotEqual(key, read(row, targets, {})[1])
        self.assertEqual(output_kind("History/query/QueryKt.class", "java-history"), "facade")
        self.assertEqual(output_kind("HistoryEdit/query/QueryKt.class", "header-history"), "facade")
        self.assertEqual(output_kind("boundary/ReflektAnnotationFactory_abc.class", "selectors"), "annotation")
        self.assertEqual(output_kind("boundary/Request.class", "selectors"), "other_class")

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

    def test_failed_programs_supply_only_separate_leads_and_reject_malformed_reports(self):
        plan, rows, results, _ = run(1, 0)
        plan["sites"][0].update(area="generation", descriptor="()I")
        for trial in results["0000"].values():
            trial["status"] = "application_error"
        rows[0].update(credit=None, availability="exhausted", observations=results["0000"])

        def reports(row, name):
            if name == "selectors":
                raise ValueError("Malformed summary")
            return dict.fromkeys(VERSIONS, {"calls": {"removed": [("Program", "1")], "added": [("Program", "0")]}})

        result = summarize(plan, rows, lambda r, p: self.fail("No surviving output"), reports)
        self.assertEqual(result["failed_application_hints"], {"calls_or_warnings": 1, "unverified_report": 1})
        self.assertFalse(result["report_hints"])
        self.assertEqual(result["artifacts"], {"no_survival": 1})
        self.assertEqual((result["uncredited"], result["frozen_ceiling"]), (1, 0))
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "Query.log").write_text("info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 "
                                           "indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%\n")
            with self.assertRaises(ValueError):
                report_fields(root, check=True)
            baseline = root / "controls" / VERSIONS[0] / "selectors/control"
            baseline.mkdir(parents=True)
            (root / "Query.log").rename(baseline / "Query.log")
            row = dict(id="first", shard=0, observations=results["0000"])
            with self.assertRaisesRegex(ValueError, "missing summary"):
                report_reader(root, 1)(row, "selectors")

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
        self.assertEqual((result["minimum"], result["target"]), (3, 6))
        self.assertNotIn("passed", result)
        self.assertEqual(result["artifacts"], dict(both_changed=1, one_changed=1, unchanged=2, no_survival=1))
        self.assertEqual(result["trials"]["survived"], 6)
        self.assertEqual(result["outcomes"]["survived"], 4)
        self.assertEqual(result["remaining_pairs"], 1)
        self.assertEqual(result["sites"][-1]["remaining"], ["hidden"])
        for counts in result["groups"].values():
            self.assertEqual(sum(group["sites"] for group in counts.values()), 5)
        with self.assertRaises(ValueError):
            summarize(plan, rows[:-1], None)

    def test_target_details_keep_asymmetric_failures_separate_from_credit(self):
        plan, rows, results, _ = run(3, 0)
        first, second = VERSIONS
        for site, row in zip(plan["sites"], rows, strict=True):
            site.update(area="generation", descriptor="()I")
            row.update(credit=None, availability="exhausted", observations=results[row["id"]])
        failed = dict(status="compiler_error", exit=2, unit="Selectors")
        observed = dict(status="unconfirmed", values={"application": "partial"})
        for row, left, right in [(rows[0], failed, observed), (rows[1], observed, failed)]:
            row["observations"]["selectors"] = dict(status="version_disagreement",
                                                      versions={first: left, second: right})
        rows[0]["observations"]["enums"] = dict(status="harness_error", versions={
            first: dict(status="harness_error", reason="Missing marker"), second: dict(status="timed_out"),
        })
        rows[0]["availability"] = "blocked"
        rows[2].update(credit={"profile": "enums"}, availability="credited")
        rows[2]["observations"]["selectors"] = dict(status="timed_out")
        result = summarize(plan, rows, lambda r, p: [])
        self.assertEqual(result["uncredited"], 2)
        self.assertEqual(result["sites"][0]["failed_targets"], {
            "selectors": {first: failed, second: {"status": "unconfirmed"}},
            "enums": rows[0]["observations"]["enums"]["versions"],
        })
        self.assertEqual(result["disagreements"], [
            dict(targets={first: "compiler_error", second: "unconfirmed"}, trials=1),
            dict(targets={first: "unconfirmed", second: "compiler_error"}, trials=1),
        ])
        self.assertEqual(result["blocking_trials"], [
            dict(id="0000", profile="enums", status="harness_error", credited=False),
            dict(id="0002", profile="selectors", status="timed_out", credited=True),
        ])
        del rows[1]["observations"]["selectors"]["versions"][second]
        with self.assertRaisesRegex(ValueError, "Incomplete target"):
            summarize(plan, rows, lambda r, p: [])

    def test_different_one_sided_changes_do_not_make_a_pair(self):
        _, rows, results, _ = run(1, 0)
        row = dict(rows[0], observations=results["0000"], availability="untried")
        targets = {"selectors": VERSIONS[:1], "enums": VERSIONS[1:]}
        entry = classify(row, lambda _, profile: targets[profile])
        self.assertEqual(entry["artifacts"], "one_changed")
        self.assertEqual(entry["changed_targets"], targets)
