import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_audit import baseline, classify, load_adapters, observe, requests, sample
from compiler_mutation.plan import VERSIONS
from compiler_profile_diagnostics import WIRE, risks, unsupported_warnings, wire
from compiler_profile_inputs import FIXTURES, PROFILES, partition_source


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

    def test_failed_controls_identify_every_failed_process_without_dumping_output(self):
        compiler = dict(status="compiler_error", exit=1, unit="OuterArguments")
        failed = dict(status="application_error", exit=2)
        with self.assertRaises(ValueError) as raised:
            baseline("outer", compiler, self.control, failed, 4)
        self.assertEqual("outer control execution failed (oracle=compiler_error[OuterArguments] exit 1, "
                         "coverage=application_error exit 2)", str(raised.exception))
        with self.assertRaisesRegex(ValueError, "control=timed_out"):
            baseline("classes", self.control, dict(status="timed_out"), self.marked, 4)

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
        lines = (FIXTURES / "Inherited.kt").read_text().splitlines()
        (line, column), = [(i, s.index("memberProperties") + 1)
                           for i, s in enumerate(lines, 1) if ".memberProperties" in s and "Joined" in s]
        site = f"Inherited.kt:{line}:{column}"
        (import_site,) = [f"Inherited.kt:{i}:{s.index('memberProperties') + 1}"
                          for i, s in enumerate(lines, 1) if s.startswith("import ") and ".memberProperties" in s]
        summary = ("i: Reflekt compilation report: calls=1 constants=0 direct=0 standard=0 indexed=1 "
                   "fallback=0 unsupported=0 supportedCoverage=100.0%")
        decision = (f"i: {site} Reflekt decision 1 KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|"
                    "GET|memberProperties|1||kotlin.collections.Collection|false Indexed risk=true")
        message = f"i: {site} Reflekt REPORT: memberProperties (indexed operation may require JVM fallback)"
        partial = summary + "\n" + decision
        complete = partial + "\n" + message
        self.assertEqual(risks(complete, "inherited"), ["memberProperties"])
        self.assertEqual(risks(partial.replace("risk=true", "risk=false"), "inherited"), [])
        empty = summary.replace("calls=1", "calls=0").replace("indexed=1", "indexed=0").replace("100.0%", "n/a")
        duplicate = complete.replace("calls=1", "calls=2").replace("indexed=1", "indexed=2")
        duplicate += "\n" + decision.replace("decision 1", "decision 2") + "\n" + message
        direct = complete.replace("direct=0", "direct=1").replace("indexed=1", "indexed=0").replace("Indexed", "Direct")
        for bad in (partial, direct, complete.replace("REPORT: memberProperties", "REPORT: properties"),
                    partial + "\n" + message.replace(site, "Inherited.kt:5:9"), empty, duplicate,
                    complete.replace(site, import_site),
                    complete.replace("Inherited.kt", "Other.kt"), complete.replace(site, "Inherited.kt:5:9"),
                    complete.replace("memberProperties", "member"), complete.replace("memberProperties", "constructors")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                risks(bad, "inherited")

    def test_unsupported_warnings_require_the_exact_call_and_unrelated_control(self):
        def site(name):
            lines = (FIXTURES / "Enums.kt").read_text().splitlines()
            (row, column), = [(row, text.index(name) + 1) for row, text in enumerate(lines, 1) if name in text]
            return f"Enums.kt:{row}:{column}"

        summary = ("i: Reflekt compilation report: calls=2 constants=1 direct=0 standard=0 "
                   "indexed=0 fallback=0 unsupported=1 supportedCoverage=50.0%")
        anchor = (f"i: {site('isFinal')} Reflekt decision 1 KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|"
                  "GET|isFinal|0||kotlin.Boolean|false Constant risk=false")
        location = site("valueOf")
        decision = (f"i: {location} Reflekt decision 2 KOTLIN|kotlin.reflect.KVariance||FUNCTION|"
                    "valueOf|0|kotlin.String|kotlin.reflect.KVariance|false Unsupported risk=true")
        message = f"i: {location} Reflekt REPORT: valueOf (unsupported operation requires JVM reflection)"
        log = "\n".join((summary, anchor, decision, message))
        self.assertEqual(unsupported_warnings(log), [location.removeprefix("Enums.kt:") + " valueOf"])
        control = summary.replace("calls=2", "calls=1").replace("unsupported=1", "unsupported=0").replace("50.0", "100.0")
        self.assertEqual(unsupported_warnings(control + "\n" + anchor), [])
        for bad in (log.replace(message, ""), log + "\n" + message,
                    log.replace("Unsupported", "Indexed"), log.replace("KVariance", "Foreign"),
                    log.replace(location, site("ordinal")), log.replace("valueOf", "values"),
                    log.replace("requires JVM reflection", "unrelated reason"),
                    log.replace("Enums.kt", "Other.kt"), log.replace("risk=false", "risk=true")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                unsupported_warnings(bad)

    def test_foreign_enum_requires_a_custom_method_diagnostic_at_its_call(self):
        def locate(prefix, method):
            lines = (FIXTURES / "ForeignEnum.kt").read_text().splitlines()
            (row, column), = [(i, s.index(method) + 1) for i, s in enumerate(lines, 1) if prefix + method in s]
            return f"ForeignEnum.kt:{row}:{column}"

        owner = "kotlinx.reflect.lite.foreign.Shade"
        call = locate(".", "pigment")
        anchor = locate(".", "isFinal")
        log = "\n".join((
            "i: Reflekt compilation report: calls=2 constants=1 direct=0 standard=0 "
            "indexed=0 fallback=0 unsupported=1 supportedCoverage=50.0%",
            f"i: {call} Reflekt decision 1 LITE|{owner}|{owner}|FUNCTION|pigment|0||kotlin.Int|false "
            "Unsupported risk=true",
            f"i: {call} Reflekt REPORT: pigment (unsupported operation requires JVM reflection)",
            f"i: {anchor} Reflekt decision 2 KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|"
            "GET|isFinal|0||kotlin.Boolean|false Constant risk=false",
        ))
        self.assertEqual(unsupported_warnings(log, "foreign"), ["pigment"])
        for bad in (log.replace(call, locate("fun ", "pigment")), log.replace("LITE|", "KOTLIN|"),
                    log.replace("Shade", "Other"), log.replace("pigment", "name")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                unsupported_warnings(bad, "foreign")

    def test_replacement_uses_the_old_library_only_after_the_new_classes_at_runtime(self):
        with TemporaryDirectory() as work:
            folder = Path(work) / "control"
            classes = folder / "classes"
            old = Path(work) / "Library-external"
            cp = dict(runtime="runtime.jar", full="full.jar", dsl="dsl.jar", compiler="k2.jar")
            commands = []

            def capture(args, output, timeout):
                commands.append(list(map(str, args)))
                if output.stem == "application":
                    output.write_text(PROFILES["replacement"][-1])
                else:
                    classes.mkdir(exist_ok=True)
                    output.write_text("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                                      "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a\n")
                return 0

            result = observe(cp, folder, "replacement", "plugin.jar", [old], capture, Path(work))
            self.assertEqual(result["status"], "ok")
            consumer, revision, application = commands
            self.assertEqual([Path(c[-1]).name for c in (consumer, revision)], ["Retained.kt", "Replacement.kt"])
            self.assertIn(str(old), consumer[consumer.index("-classpath") + 1].split(os.pathsep))
            self.assertNotIn(str(old), revision[revision.index("-classpath") + 1].split(os.pathsep))
            self.assertEqual(application[application.index("-cp") + 1].split(os.pathsep),
                             [str(classes), "runtime.jar", "dsl.jar", str(old)])

    def test_partition_inputs_have_exact_entries_and_both_other_declaration_kinds(self):
        lines = partition_source().splitlines()
        self.assertEqual(lines[:4], ["package boundary", "class First", "class Last", "val flag = true"])
        self.assertEqual(lines[4:], [f"fun entry{i}() = {i}" for i in range(97)])
        self.assertIn(f"|97|{sum(range(97))}|", PROFILES["partitions"][-1])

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
