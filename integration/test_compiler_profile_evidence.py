from pathlib import Path
from zipfile import ZipFile
from tempfile import TemporaryDirectory
import unittest

from compiler_audit import observations
from compiler_profile_inputs import PROFILES
from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, file_hash
from compiler_mutation.runner import SampleError, artifact
from compiler_profile_evidence import archive_digest, compact, decide, replay
from test_compiler_profile_reports import selector_log


NAME = "selectors"
VALUE = PROFILES[NAME][-1]


def observation(value=VALUE, marks=(), binary="same"):
    return dict(status="ok", artifact=binary, values={"application": value, "REPORT.calls": 9},
                hits={"Selectors": list(marks)}, caller=None)


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        package = self.folder / "classes/boundary"
        package.mkdir(parents=True)
        (package / "SelectorsKt.class").write_bytes(b"fixture")
        (self.folder / "Selectors.log").write_text(selector_log() + "Reflekt mutation site 5\n")
        (self.folder / "application.log").write_text(VALUE + "\n")
        save(self.folder / "processes.json", [["Selectors", 0], ["application", 0]])
        self.record = observation(marks=[5], binary=artifact(self.folder / "classes"))
        self.write_receipt()

    def write_receipt(self):
        logs = {p.name: file_hash(p) for p in self.folder.glob("*.log")}
        save(self.folder / "receipt.json", dict(self.record, logs=logs))

    def test_exact_status_markers_logs_and_classes(self):
        self.assertEqual(replay(self.folder, NAME, "marked"), self.record)
        compact(self.folder)
        self.assertFalse((self.folder / "classes").exists())
        self.assertEqual(replay(self.folder, NAME, "marked"), self.record)
        for key, value in (("artifact", "fake"), ("hits", {"Selectors": [1]}),
                           ("values", {"application": "fake"}), ("caller", "new")):
            before = self.record[key]
            self.record[key] = value
            self.write_receipt()
            with self.subTest(key=key), self.assertRaises(ValueError):
                replay(self.folder, NAME, "marked")
            self.record[key] = before
        self.write_receipt()
        (self.folder / "application.log").write_text(VALUE.replace("left", "right"))
        with self.assertRaises(ValueError):
            replay(self.folder, NAME, "marked")
        self.write_receipt()
        with self.assertRaises(ValueError):
            replay(self.folder, NAME, "marked")

    def test_exit_and_phase_order_are_independent(self):
        for commands in ([["Selectors", 0]], [["Selectors", 0], ["application", False]],
                         [["Selectors", 0], ["application", 1]], [["Selectors", 0], ["application", None]],
                         [["application", 0], ["Selectors", 0]], [["Selectors", 1], ["application", 0]]):
            save(self.folder / "processes.json", commands)
            with self.subTest(commands=commands), self.assertRaises(ValueError):
                replay(self.folder, NAME, "marked")
        for raw, status in ((1, "application_error"), (None, "timed_out")):
            save(self.folder / "processes.json", [["Selectors", 0], ["application", raw]])
            self.record = dict(status=status)
            if raw is not None:
                self.record["exit"] = raw
            self.write_receipt()
            self.assertEqual(replay(self.folder, NAME, "marked"), self.record)

    def test_unrelated_output_is_a_harness_failure(self):
        (self.folder / "application.log").write_text("another|1\n")
        self.write_receipt()
        with self.assertRaises(ValueError):
            replay(self.folder, NAME, "marked")

    def test_attempt_cannot_be_substituted_for_another_slot(self):
        (self.folder / "Selectors.log").write_text(selector_log() + "Reflekt mutation site 4\n")
        self.record["hits"]["Selectors"] = [4]
        self.write_receipt()
        parsed = replay(self.folder, NAME, "marked")
        before = {v: (observation(), {"Selectors": [5]}) for v in VERSIONS}
        outcome = decide(before, 5, dict.fromkeys(VERSIONS, parsed))
        self.assertEqual(outcome["status"], "harness_error")


    def test_js_detects_replacing_a_subtype_without_changing_cardinality(self):
        def read(member, marked=False):
            log = "Reflekt mutation site 5\n" if marked else ""
            row = observations("js", f"portable.js|1|1|[Child]|[{member}]", {"PortableJs": log}, True)
            return dict(row, caller=None)

        before = {v: (read("Child"), {"PortableJs": [5]}) for v in VERSIONS}
        marked = {v: read("Other", True) for v in VERSIONS}
        plain = {v: read("Other") for v in VERSIONS}
        self.assertEqual(decide(before, 5, marked, plain)["status"], "value_change")
        with self.assertRaises(SampleError):
            observations("js", "portable.js|1|1", {"PortableJs": ""}, True)

    def test_js_has_a_second_compilation_and_separately_pinned_klib(self):
        target = self.folder / "javascript"
        (target / "klib").mkdir(parents=True)
        (target / "classes").mkdir()
        (target / "classes/PortableJs.js").write_bytes(b"program")
        klib = target / "klib/PortableJs.klib"
        with ZipFile(klib, "w") as archive:
            archive.writestr("module", b"first")
        (target / "PortableJs.log").write_text("Reflekt mutation site 5\n")
        (target / "link.log").write_text("link\n")
        (target / "application.log").write_text(PROFILES["js"][-1] + "\n")
        save(target / "processes.json", [["PortableJs", 0], ["link", 0], ["application", 0]])
        expected = dict(status="ok", values={"application": PROFILES["js"][-1]}, hits={"PortableJs": [5]},
                        artifact=artifact(target / "classes"), caller=None, klib=archive_digest(klib))
        save(target / "receipt.json", dict(expected, logs={p.name: file_hash(p) for p in target.glob("*.log")}))
        compact(target)
        self.assertEqual(replay(target, "js", "marked"), expected)
        with ZipFile(klib, "w") as archive:
            archive.writestr("module", b"second")
        with self.assertRaises(ValueError):
            replay(target, "js", "marked")

    def test_two_compiler_steps_must_hit_the_original_phases(self):
        record = dict(values={"application": "private"}, caller=None, status="ok", artifact="same")
        before = {v: (record, {"Owner": [1], "Lookup": [2]}) for v in VERSIONS}
        marked = {v: dict(record, hits={"Owner": [], "Lookup": [1]}) for v in VERSIONS}
        self.assertEqual(decide(before, 1, marked)["status"], "harness_error")
        for value in marked.values():
            value["hits"] = {"Owner": [1], "Lookup": []}
        self.assertEqual(decide(before, 1, marked)["status"], "survived")

    def test_launch_failures_and_unmarked_crashes_are_not_compiler_mutations(self):
        (self.folder / "application.log").unlink()
        for code, text, failure in (
            (1, "Error: Could not find or load main class", "harness_error"),
            (1, "Reflekt mutation site 4", "harness_error"),
            (-9, "Reflekt mutation site 5", "harness_error"),
            (137, "Reflekt mutation site 5", "harness_error"),
            (1, "Reflekt mutation site 5\nerror: No space left on device", "harness_error"),
            (137, "Reflekt mutation site 5\nexception: java.lang.OutOfMemoryError: Java heap space", "compiler_error"),
            (1, "Reflekt mutation site 5\nerror: invalid IR", "compiler_error"),
        ):
            with self.subTest(code=code, text=text):
                (self.folder / "Selectors.log").write_text(text + "\n")
                save(self.folder / "processes.json", [["Selectors", code]])
                self.record = dict(status="compiler_error", exit=code, unit="Selectors")
                self.write_receipt()
                observed = replay(self.folder, NAME, "marked", checked=(5, {"Selectors": [5]}))
                self.assertEqual(observed["status"], failure)
                self.assertEqual(observed["exit"], code)

    def test_failed_compilation_never_needs_an_application_or_awards_points(self):
        (self.folder / "application.log").unlink()
        save(self.folder / "processes.json", [["Selectors", 1]])
        self.record = dict(status="compiler_error", exit=1, unit="Selectors")
        self.write_receipt()
        self.assertEqual(replay(self.folder, NAME, "marked"), self.record)
        self.record["exit"] = 2
        self.write_receipt()
        with self.assertRaises(ValueError):
            replay(self.folder, NAME, "marked")


class PairTest(unittest.TestCase):
    def setUp(self):
        self.before = {v: (observation(), {"Selectors": [5]}) for v in VERSIONS}
        self.after = VALUE.replace("left", "right")
        self.marked = dict.fromkeys(VERSIONS, observation(self.after, [5], "changed"))
        self.plain = dict.fromkeys(VERSIONS, observation(self.after, [], "changed"))

    def test_only_matching_behavior_requests_repeats(self):
        self.assertEqual(decide(self.before, 5, self.marked)["status"], "repeat")
        outcome = decide(self.before, 5, self.marked, self.plain)
        self.assertEqual(outcome["status"], "value_change")
        self.assertEqual(outcome["witnesses"], {"application": [VALUE, self.after]})
        same = dict.fromkeys(VERSIONS, observation(VALUE, [5], "different"))
        self.assertEqual(decide(self.before, 5, same)["status"], "survived")
        with self.assertRaises(ValueError):
            decide(self.before, 5, same, self.plain)
        altered = dict(self.marked)
        altered[VERSIONS[-1]] = observation(VALUE.replace("no match", "match"), [5])
        self.assertEqual(decide(self.before, 5, altered)["status"], "version_disagreement")
        with self.assertRaises(ValueError):
            decide(self.before, 5, {VERSIONS[0]: self.marked[VERSIONS[0]]})

    def test_one_timeout_must_not_look_like_a_successful_version_disagreement(self):
        for version in VERSIONS:
            for other in (observation(VALUE, [5]), self.marked[version], dict(status="compiler_error")):
                with self.subTest(version=version, other=other):
                    observed = dict.fromkeys(VERSIONS, other)
                    observed[version] = dict(status="timed_out")
                    result = decide(self.before, 5, observed)
                    self.assertEqual(result["status"], "timed_out")
                    self.assertEqual(result["versions"][version], dict(status="timed_out"))

    def test_crashes_and_changed_repeats_do_not_confirm_a_result(self):
        for state in ("compiler_error", "application_error", "timed_out", "report_error", "harness_error"):
            broken = dict.fromkeys(VERSIONS, dict(status=state))
            self.assertEqual(decide(self.before, 5, broken)["status"], state)
            self.assertEqual(decide(self.before, 5, self.marked, broken)["status"], "unstable")
        result = decide(self.before, 5, self.marked, self.marked)
        self.assertEqual(result["status"], "unstable")


if __name__ == "__main__":
    unittest.main()
