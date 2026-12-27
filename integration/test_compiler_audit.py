import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_audit import PROFILES, VERSIONS, WIRE, baseline, classify, load_adapters, requests, risks, sample, wire


def record(value=PROFILES["classes"][-1], hits=None, caller="fixed", artifact="classes"):
    return dict(status="ok", values={"application": value}, hits={"Library": hits or []},
                caller=caller, artifact=artifact)


def report(*names):
    owner = "kotlinx.reflect.lite.foreign.Foreign"
    lines = ["i: Reflekt compilation report: calls=4 constants=0 direct=0 standard=0 "
             "indexed=0 fallback=0 unsupported=4 supportedCoverage=0.0%"]
    for i, raw in enumerate(("|", "%", ",", "été"), 1):
        site = f"i: Diagnostics.kt:12:{i} Reflekt"
        if names:
            lines.append(f"{site} decision {i} LITE|{owner}|{owner}|FUNCTION|{names[i-1]}|0||kotlin.Int|false "
                         "Unsupported risk=true")
        lines.append(f"{site} REPORT: {raw} (unsupported operation requires JVM reflection)")
    return "\n".join(lines)


class CompilerAuditTest(unittest.TestCase):
    def setUp(self):
        self.control = record()
        self.hits = baseline("classes", record(artifact="full"), self.control, record(hits=[1, 2]), 4)
        self.value = "binary.descendants|1|[]"
        self.marked = record(self.value, [1])
        self.plain = record(self.value)

    def test_only_confirmed_observation_counts(self):
        def status(row, repeat=None):
            return classify(self.control, self.hits, 1, row, repeat)["status"]
        self.assertEqual(status(self.marked), "repeat")
        self.assertEqual(status(self.marked, self.plain), "value_change")
        self.assertEqual(status(record(hits=[1], artifact="different")), "survived")
        self.assertEqual(status(self.marked, self.control), "unstable")
        self.assertEqual(status(self.marked, self.marked), "unstable")
        self.assertEqual(status(self.marked, dict(self.plain, hits={})), "unstable")
        self.assertEqual(status(self.marked, record(self.value, artifact="different")), "unstable")
        for reason in ("compiler_error", "application_error", "report_error", "timed_out"):
            self.assertEqual(status({"status": reason}), reason)
            self.assertEqual(status(self.marked, {"status": reason}), "unstable")

    def test_confirm_both_js_and_klib_bytes_without_markers(self):
        for key in ("artifact", "klib"):
            changed = dict(self.marked, klib="same")
            plain = dict(self.plain, klib="same")
            self.assertEqual(classify(self.control, self.hits, 1, changed, plain)["status"], "value_change")
            plain[key] = "different"
            self.assertEqual(classify(self.control, self.hits, 1, changed, plain)["status"], "unstable")

    def test_public_warnings_are_separate(self):
        for result, warnings in ((self.control, ["members"]), (self.marked, []), (self.plain, [])):
            result["values"] = {"application": "same", "REPORT.fallback": warnings}
        response = classify(self.control, self.hits, 1, self.marked, self.plain)
        self.assertEqual(response, dict(status="diagnostic_change", witnesses={"REPORT.fallback": [["members"], []]}))

    def test_control_and_markers_are_mandatory(self):
        for broken in (record("unexpected"), record(hits=[1], caller="other"), record(hits=[1], artifact="wrong"),
                       record(hits=[1, 1]), record(hits=[4]), record(), {"status": "compiler_error"}):
            with self.assertRaises(ValueError):
                baseline("classes", self.control, self.control, broken, 4)
        for hits in ([], [2], [1, 1]):
            with self.assertRaises(ValueError):
                classify(self.control, self.hits, 1, record(self.value, hits))
        with self.assertRaises(ValueError):
            classify(self.control, self.hits, 1, record(self.value, [1], caller="changed"))
        with self.assertRaises(ValueError):
            classify(self.control, self.hits, 3, record(self.value, [3]))

    def test_incomplete_or_foreign_logs_are_not_evidence(self):
        for log in ("", "noise", "noise\n" + self.value, self.value + "\n" + self.value,
                    "binary.descendants|1", "binary.descendants|1|", "binary.descendants|1|[]|other"):
            with self.assertRaises(ValueError):
                sample(log, self.value)
        self.assertEqual(sample(self.value, self.value), self.value)
        for log in ("", report(*WIRE).replace("calls=4", "calls=3"), report().rsplit("\n", 1)[0],
                    report(*WIRE).replace("12:1 Reflekt decision", "12:2 Reflekt decision"),
                    report(*WIRE).replace("decision 2", "decision 6")):
            with self.assertRaises(ValueError):
                wire(log)
        self.assertEqual(wire(report(*WIRE)), WIRE)
        self.assertEqual(wire(report()), [])
        self.assertEqual(wire(report("|", "%", ",", "été")), ["|", "%", ",", "été"])

    def test_risk_report_is_checked_against_source(self):
        partial = ("i: Reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=1 "
                   "fallback=0 unsupported=0 supportedCoverage=100.0%\n"
                   "i: File.kt:5:9 Reflekt decision 1 KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|"
                   "GET|members|0||kotlin.collections.Collection|false Indexed risk=true")
        complete = partial + "\ni: File.kt:5:9 Reflekt REPORT: members (indexed operation may require JVM fallback)"
        self.assertEqual(risks(complete), ["members"])
        for bad in (partial, complete.replace("REPORT: members", "REPORT: properties"),
                    complete.replace("5:9 Reflekt REPORT", "5:8 Reflekt REPORT")):
            with self.assertRaises(ValueError):
                risks(bad)

    def test_adapter_inputs_reject_wrong_plugin_version_and_full_leak(self):
        rows = {v: dict(lite=f"kotlinx.reflect.lite-1.2.0-RC.jar{os.pathsep}kotlin-metadata-jvm-{v}.jar",
                        bridge="reflekt-lite-snapshot.jar", serde="kotlinx-serialization-core-jvm-1.11.0.jar",
                        encoder=f"kotlin-serialization-compiler-plugin-embeddable-{v}.jar") for v in VERSIONS}
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "adapters.json"
            path.write_text(json.dumps(rows))
            cp = {v: {} for v in VERSIONS}
            load_adapters(cp, path)
            self.assertEqual(cp, rows)
            version, other = VERSIONS
            for key, value in (("encoder", rows[other]["encoder"]), ("lite", rows[version]["lite"] + os.pathsep + "kotlin-reflect.jar")):
                path.write_text(json.dumps({**rows, version: {**rows[version], key: value}}))
                with self.assertRaises(ValueError):
                    load_adapters(cp, path)

    def test_exact_ids_instead_of_position_or_prefix(self):
        plan = dict(selected=["pinned"], sites=[dict(id="pinned", owner="FileAnalyzer")])
        self.assertEqual(requests(plan, ["classes=pinned"]), {"classes": {"pinned": (0, "FileAnalyzer")}})
        for args in (["classes=pin"], ["classes=0"], ["classes=pinned,pinned"], ["absent=pinned"],
                     ["hidden=pinned", "hidden=pinned"]):
            with self.assertRaises(ValueError):
                requests(plan, args)


if __name__ == "__main__":
    unittest.main()
