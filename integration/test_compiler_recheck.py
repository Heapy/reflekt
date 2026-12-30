from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, file_hash
from compiler_profile_inputs import PROFILES, units
from compiler_profile_diagnostics import observations
from test_compiler_portable_binary import messages, stock
from recheck_compiler_profiles import assess, updated
from test_compiler_profile_reports import selector_log


class ArchiveReviewTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.profile = "selectors"
        self.value = PROFILES[self.profile][-1]
        control = dict(status="ok", artifact="bytecode", values={"application": self.value, "REPORT.calls": 9},
                       caller=None, hits={"Selectors": []})
        self.before = {v: (control, {"Selectors": [2]}) for v in VERSIONS}

    def write(self, version, log, value=None, role="marked"):
        folder = self.root / version / role
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "Selectors.log").write_text(log)
        (folder / "application.log").write_text((value or self.value) + "\n")
        receipt = dict(status="ok", artifact="bytecode", values={"application": value or self.value}, caller=None,
                       hits={"Selectors": [2] if role == "marked" else []},
                       logs={f.name: file_hash(f) for f in folder.glob("*.log")})
        save(folder / "receipt.json", receipt)
        return folder

    def control(self, profile, version, lines, raw=None, diagnosed=True):
        folder = self.root / version / profile / "control"
        folder.mkdir(parents=True)
        expected = PROFILES[profile][-1]
        (folder / "application.log").write_text((raw or expected) + "\n")
        for unit, text in zip(units(profile), lines, strict=True):
            (folder / (unit + ".log")).write_text(text)
        values = {"application": expected}
        if diagnosed:
            values.update(observations(profile))
        save(folder / "receipt.json", dict(status="ok", values=values,
                                          logs={f.name: file_hash(f) for f in folder.glob("*.log")}))
        return folder

    def test_normalize_only_the_valid_original_target_before_comparing_with_the_receipt(self):
        profile = "member-contract"
        summary = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                   "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a\n")
        for version, getter, other in [("2.4.21", "PUBLIC", "2.5.0"), ("2.5.0", "INTERNAL", "2.4.21")]:
            raw = PROFILES[profile][-1].replace("matches target",
                f"[<get-entries>[]:EnumEntries<Phase>:{getter}/final, entries[]:EnumEntries<Phase>:PUBLIC/final]")
            folder = self.control(profile, version, [summary], raw)
            self.assertEqual(updated(folder, profile, version)["status"], "ok")
            with self.assertRaisesRegex(ValueError, "application response"):
                updated(folder, profile, other)

    def test_portable_controls_use_raw_messages_without_inventing_a_jvm_index_summary(self):
        version = VERSIONS[0]
        views = self.control("portable-views", version, [""])
        self.assertEqual(updated(views, "portable-views", version)["status"], "ok")
        reader = self.control("portable-binary", version, ["", "\n".join(messages(version)) + "\n"])
        values = updated(reader, "portable-binary", version)["values"]
        self.assertEqual(len(values["REPORT.portable"]), 2)
        self.assertEqual(updated(reader, "portable-binary", VERSIONS[-1])["status"], "report_error")
        filtered = self.control("portable-filter", version, ["", "\n".join(stock(version)) + "\n"])
        self.assertEqual(updated(filtered, "portable-filter", version)["values"]["REPORT.portable"], [])

    def test_archive_without_verified_report_mode_cannot_gain_portable_evidence(self):
        version = VERSIONS[0]
        reader = self.control("portable-binary", version, ["", "\n".join(messages(version)) + "\n"], diagnosed=False)
        self.assertEqual(updated(reader, "portable-binary", version)["status"], "report_error")
        filtered = self.control("portable-filter", version, ["", "\n".join(stock(version)) + "\n"], diagnosed=False)
        self.assertEqual(updated(filtered, "portable-filter", version)["status"], "report_error")

    def test_new_difference_without_plain_repeats_needs_fresh_confirmation(self):
        for v in VERSIONS:
            self.write(v, selector_log("doubled"))
        result = assess(self.root, self.profile, 2, self.before, "survived")
        self.assertEqual(result["status"], "needs_unmarked_confirmation")
        self.assertEqual(result["observed"]["REPORT.calls"], [9, 11])
        self.assertNotIn("credit", result)
        self.write(VERSIONS[0], selector_log("omitted"))
        self.assertEqual(assess(self.root, self.profile, 2, self.before, "survived")["status"], "version_disagreement")

    def test_invalid_summary_is_never_an_extra_detection(self):
        for v in VERSIONS:
            self.write(v, selector_log().replace("calls=9", "calls=-1"))
        result = assess(self.root, self.profile, 2, self.before, "survived")
        self.assertEqual(result["status"], "report_error")
        self.assertNotIn("credit", result)

    def test_old_repeats_are_required_on_the_same_observation_and_same_artifact(self):
        for v in VERSIONS:
            self.write(v, selector_log(), self.value.replace("left", "right"))
            self.write(v, selector_log(), self.value.replace("left", "right"), "plain")
        self.assertEqual(assess(self.root, self.profile, 2, self.before, "value_change")["status"], "value_change")
        self.write(VERSIONS[0], selector_log("omitted"), self.value.replace("left", "right"), "plain")
        self.assertEqual(assess(self.root, self.profile, 2, self.before, "value_change")["status"], "unstable")

    def test_updated_observer_refuses_a_different_application_response(self):
        folder = self.write(VERSIONS[0], selector_log())
        (folder / "application.log").write_text(self.value.replace("left", "right"))
        with self.assertRaises(ValueError):
            updated(folder, self.profile)


if __name__ == "__main__":
    unittest.main()
