from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import compiler_audit as audit
from compiler_oracle_modes import history_result, mode_profiles
from compiler_profile_diagnostics import emitted, observations
from compiler_mutation.runner import SampleError
from compiler_profile_inputs import PROFILES, source_hashes, units
from compiler_profile_history import validate
from compiler_profile_routes import passes
from recheck_compiler_profiles import updated


NAME = "java-history"
OLD = "history|previous:4|[equals, hashCode, previous, toString]/[equals, hashCode, previous, toString]/null"
NEW = "history|current:4|[current, equals, hashCode, toString]/[current, equals, hashCode, toString]/17"
STALE = OLD.replace("previous:4", "current:4")
FRESH = "IC-STEP: false [Ancestor.kt, Canary.kt, IndexedLeaf.kt, LiteralLeaf.kt, Query.kt] OK\n"
EDIT = ("IC-STEP: true [Ancestor.kt] OK\n"
        "IC-MSG: Process MembersChanged(fqName = sample.Ancestor, names = [current, previous])\n"
        "IC-MSG: /tmp/Canary.kt is marked dirty: dirty member sample#HISTORY\n"
        "IC-STEP: true [Ancestor.kt, Canary.kt] OK\n"
        "IC-MSG: Incremental compilation completed\n")


def logs():
    return dict(History=FRESH, HistoryEdit=EDIT, HistoryClean=FRESH,
                initial=OLD, clean=NEW)


class HeaderHistoryTests(unittest.TestCase):
    profile = "header-history"
    saved = "header|previous:1|Desk:[]"
    current = "header|current:1|Desk:[region]"
    stale = "header|current:1|Desk:[]"

    def timeline(self, *additional):
        fresh = "IC-STEP: false [Ancestor.kt, Canary.kt, Model.kt, Nodes.kt, Query.kt] OK\n"
        changes = "IC-MSG: Process SignatureChanged(fqName = sample.Region)\n"
        files = ("Model.kt", *additional)
        changes += "".join(f"IC-MSG: /tmp/{f} is marked dirty: dirty member sample#Region\n" for f in files)
        refresh = EDIT.replace("Canary.kt]", "Canary.kt, " + ", ".join(files) + "]")
        edit = refresh.replace("IC-STEP: true [Ancestor.kt,", changes + "IC-STEP: true [Ancestor.kt,")
        return dict(History=fresh, HistoryEdit=edit, HistoryClean=fresh, initial=self.saved, clean=self.current)

    def test_only_the_incremental_result_can_omit_the_enum(self):
        self.assertEqual(PROFILES[self.profile][-1], self.current)
        self.assertEqual(passes(self.profile), 4)
        self.assertEqual(observations(self.profile), {"REPORT.fallback": []})
        for plugin, files, result in [(False, (), self.current), (True, ("Nodes.kt", "Query.kt"), self.current),
                                      (True, (), self.stale), (True, ("Nodes.kt",), self.stale)]:
            row = validate(self.timeline(*files), result, audit.sample, plugin, self.profile)
            self.assertEqual(set(row), {"History", "HistoryEdit", "HistoryRefresh", "HistoryClean"})

    def test_only_clean_histories_can_run_report_and_strict_with_independent_caches(self):
        self.assertIn(self.profile, mode_profiles())
        self.assertIn("retention-history", mode_profiles())
        self.assertNotIn(NAME, mode_profiles())
        expected = {"application": self.current, "REPORT.fallback": []}
        with TemporaryDirectory() as work:
            path = Path(work)
            samples = self.timeline("Nodes.kt", "Query.kt") | dict(application=self.current)
            for name, value in samples.items():
                (path / f"{name}.log").write_text(value)
            for phase in units(self.profile):
                folder = path / "classes" / phase
                folder.mkdir(parents=True)
                (folder / "Query.class").write_bytes(b"query")

            def read(policy="STRICT"):
                return history_result(path, self.profile, "2.5.0", expected, policy)

            self.assertEqual(read(), audit.artifact(path / "classes"))
            with self.assertRaises(ValueError):
                read("REPORT")
            edit = path / "HistoryEdit.log"
            for notice in ("Reflekt mutation site 77", "warning: skipped file",
                           "Query.kt:8:33: error: reflekt STRICT: companionObject",
                           "info: reflekt compilation report: calls=0"):
                edit.write_text(samples["HistoryEdit"] + notice + "\n")
                with self.subTest(notice=notice), self.assertRaises(ValueError):
                    read()
            edit.write_text(samples["HistoryEdit"])
            (path / "classes" / "HistoryClean" / "Query.class").unlink()
            with self.assertRaisesRegex(ValueError, "Incomplete history"):
                read()

    def test_archive_review_checks_the_original_incremental_inputs_and_clean_reference(self):
        empty = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                 "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a\n")
        for value, files in ((self.current, ("Nodes.kt", "Query.kt")), (self.stale, ())):
            with self.subTest(value=value), TemporaryDirectory() as work:
                root = Path(work)
                raw = self.timeline(*files)
                for phase in units(self.profile):
                    raw[phase] = empty + raw[phase]
                raw["HistoryEdit"] += empty
                for name, text in (raw | dict(application=value)).items():
                    (root / f"{name}.log").write_text(text)
                receipt = dict(status="ok", values={"application": value, "REPORT.fallback": []},
                               logs={p.name: audit.file_hash(p) for p in root.glob("*.log")})
                audit.save(root / "receipt.json", receipt)
                self.assertEqual(updated(root, self.profile, "2.5.0")["values"], receipt["values"])
                clean = root / "clean.log"
                clean.write_text(self.stale)
                receipt["logs"][clean.name] = audit.file_hash(clean)
                audit.save(root / "receipt.json", receipt)
                with self.assertRaisesRegex(SampleError, "Invalid history controls"):
                    updated(root, self.profile, "2.5.0")

    def test_both_lookups_and_the_unchanged_sources_are_checked(self):
        complete = self.timeline("Nodes.kt", "Query.kt")
        for plugin, timeline, result in (
            (False, complete, self.current), (True, self.timeline("Query.kt"), self.current),
            (True, self.timeline("Nodes.kt"), self.current), (True, self.timeline(), self.saved),
            (True, complete | dict(initial=self.stale), self.current), (True, complete | dict(clean=self.stale), self.stale),
            (True, complete, self.current.replace("Desk", "null")),
            (True, complete, self.current.replace("region", "region, region")),
        ):
            with self.subTest(result=result), self.assertRaises(SampleError):
                validate(timeline, result, audit.sample, plugin, self.profile)
        for token in ("sample.Region", "Model.kt is", "Nodes.kt is", "Query.kt is", "sample#HISTORY",
                      "Ancestor.kt]", "Canary.kt, Model.kt", "Incremental compilation completed"):
            bad = complete | dict(HistoryEdit=complete["HistoryEdit"].replace(token, "missing"))
            with self.subTest(token=token), self.assertRaises(SampleError):
                validate(bad, self.current, audit.sample, True, self.profile)


class RetentionHistoryTests(unittest.TestCase):
    profile = "retention-history"
    saved = "retention|previous:1|0"
    current = "retention|current:1|1"
    stale = "retention|current:1|0"

    def timeline(self, query):
        source = "false [Ancestor.kt, Canary.kt, Model.kt, Query.kt] OK"
        changed = ("IC-MSG: Process SignatureChanged(fqName = sample.Tag)\n"
                   "IC-MSG: /tmp/Model.kt is marked dirty: dirty member sample#Tag\n")
        if query:
            changed += "IC-MSG: /tmp/Query.kt is marked dirty: dirty member sample#Tag\n"
        steps = "Canary.kt, Model.kt, Query.kt]" if query else "Canary.kt, Model.kt]"
        edit = EDIT.replace("Canary.kt]", steps).replace("IC-STEP: true [Ancestor.kt,",
                                                        changed + "IC-STEP: true [Ancestor.kt,")
        return dict(History="IC-STEP: " + source, HistoryEdit=edit, HistoryClean="IC-STEP: " + source,
                    initial=self.saved, clean=self.current)

    def test_only_the_delayed_observation_may_be_stale(self):
        self.assertEqual(PROFILES[self.profile][-1], self.current)
        self.assertEqual(passes(self.profile), 4)
        self.assertEqual(observations(self.profile), {"REPORT.fallback": []})
        for plugin, query, value in [(False, False, self.current), (True, True, self.current), (True, False, self.stale)]:
            phases = validate(self.timeline(query), value, audit.sample, plugin, self.profile)
            self.assertEqual(set(phases), {"History", "HistoryEdit", "HistoryRefresh", "HistoryClean"})
        inputs = self.timeline(False)
        for changes, value in (
            (dict(clean=self.stale), self.stale), (dict(initial=self.current), self.stale),
            ({}, self.current), ({}, self.saved), ({}, "retention|current:1|missing"),
            (dict(HistoryEdit=inputs["HistoryEdit"].replace("sample.Tag", "sample.Other")), self.stale),
            (dict(HistoryEdit=inputs["HistoryEdit"].replace("sample#Tag", "sample#Other")), self.stale),
            (dict(HistoryEdit=inputs["HistoryEdit"].replace("Model.kt]", "Model.kt, Query.kt]")), self.stale),
        ):
            with self.subTest(changes=changes, value=value), self.assertRaises(SampleError):
                validate(inputs | changes, value, audit.sample, True, self.profile)
        with self.assertRaises(SampleError):
            validate(self.timeline(True), self.current, audit.sample, False, self.profile)

    def test_a_missing_query_cannot_hide_a_missing_marker_or_change_the_canary_site(self):
        hit = "Reflekt mutation site 33\n"
        report = ("info: reflekt compilation report: calls=1 constants=0 direct=1 standard=0 "
                  "indexed=0 fallback=0 unsupported=0 supportedCoverage=100.0%\n"
                  "/tmp/src/Canary.kt:8:47: info: reflekt decision 1 KOTLIN|kotlin.reflect.KClass|"
                  "kotlin.reflect.KClass|GET|annotations|0||kotlin.collections.List|false Direct risk=false\n")
        empty = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                 "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a\n")
        logs = self.timeline(False)
        logs["HistoryEdit"] = empty + logs["HistoryEdit"] + hit + report
        for phase in ("History", "HistoryClean"):
            logs[phase] += "\n" + hit + report
        row = audit.observations(self.profile, self.stale, logs, True)
        self.assertEqual(row["values"], {"application": self.stale, "REPORT.fallback": []})
        self.assertEqual(row["hits"], dict(History=[33], HistoryEdit=[], HistoryRefresh=[33], HistoryClean=[33]))
        missed = logs | dict(HistoryEdit=logs["HistoryEdit"].replace(hit, ""))
        with self.assertRaisesRegex(ValueError, "planned phases"):
            audit.classify({}, row["hits"], 33, audit.observations(self.profile, self.stale, missed, True))
        for bad in (logs["HistoryEdit"].replace("8:47", "8:46"), logs["HistoryEdit"].replace("Canary.kt:8", "Query.kt:8")):
            changed = audit.observations(self.profile, self.stale, logs | dict(HistoryEdit=bad), True)
            self.assertEqual(changed["status"], "report_error")


class JavaHistoryTests(unittest.TestCase):
    def test_public_warnings_are_compared_per_source_and_iteration(self):
        empty = ("info: reflekt compilation report: calls=0 constants=0 direct=0 standard=0 "
                 "indexed=0 fallback=0 unsupported=0 supportedCoverage=n/a\n")
        query = ("info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 "
                 "indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%\n"
                 "/tmp/run/src/Query.kt:9:38: info: reflekt decision 1 KOTLIN|kotlin.reflect.full|"
                 "kotlin.reflect.KClass|GET|memberFunctions|0||kotlin.collections.Collection|false Indexed risk=true\n")
        warning = ("/tmp/run/src/Query.kt:9:38: info: reflekt REPORT: memberFunctions "
                   "(indexed operation may require JVM fallback)\n")
        raw = dict(History=query + warning, HistoryEdit=empty, HistoryRefresh=query + warning, HistoryClean=empty)
        expected = observations(NAME)["REPORT.fallback"]
        self.assertEqual(len(expected), 12)
        before = emitted(NAME, raw, None)["REPORT.fallback"]
        self.assertEqual(before, [s for s in expected if "Query.kt:9:" in s and "Clean" not in s])
        after = emitted(NAME, raw | dict(HistoryRefresh=query.replace("risk=true", "risk=false")), None)
        self.assertEqual(after, {"REPORT.fallback": [before[0]]})
        moved = {k: v.replace("/tmp/run/", "/work/other/") for k, v in raw.items()}
        self.assertEqual(emitted(NAME, moved, None)["REPORT.fallback"], before)
        for bad in (query, (query + warning).replace("9:38", "9:39"), query.replace("KClass", "KType") + warning,
                    (query + warning).replace("/tmp/run", "/another"), (query + warning).replace("/src/", "/out/"),
                    (query + warning).replace("Query.kt", "Other.kt"), query + warning.replace("may", "will"),
                    query + warning + warning, empty + warning):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                emitted(NAME, raw | dict(HistoryRefresh=bad), None)
        with self.assertRaises(ValueError):
            emitted(NAME, raw | dict(HistoryEdit=query + warning), None)
        with self.assertRaises(ValueError):
            emitted(NAME, dict(History=empty), None)

    def test_driver_inputs_and_compiler_cost(self):
        self.assertIn(NAME, PROFILES)
        self.assertEqual(PROFILES[NAME][-1], NEW)
        self.assertEqual(units(NAME), ["History", "HistoryEdit", "HistoryClean"])
        self.assertEqual(passes(NAME), 4)
        sources = source_hashes()
        for filename in ("Ancestor.kt", "LiteralLeaf.kt", "IndexedLeaf.kt", "Bridge.java", "History.kt", "Canary.kt"):
            self.assertTrue(any(path.endswith("/" + filename) for path in sources), filename)

    def test_same_marker_must_be_accounted_for_in_each_compiler_iteration(self):
        raw = logs()
        hit = "Reflekt mutation site 33\n"
        raw["HistoryEdit"] = hit + EDIT.replace("IC-STEP: true [Ancestor.kt,", hit + "IC-STEP: true [Ancestor.kt,")
        row = audit.observations(NAME, NEW, raw, False)
        self.assertEqual(row["values"], {"application": NEW})
        self.assertEqual(row["hits"], dict(History=[], HistoryEdit=[33], HistoryRefresh=[33], HistoryClean=[]))

    def test_reject_cold_rebuild_unrelated_edit_stale_canary_and_corrupt_controls(self):
        for changes, runtime in (
            (dict(HistoryEdit=FRESH), NEW), (dict(HistoryEdit=EDIT + EDIT), NEW),
            (dict(HistoryEdit=EDIT.replace("Ancestor.kt]", "Query.kt]")), NEW),
            (dict(HistoryEdit=EDIT.replace("true", "false")), NEW),
            (dict(HistoryEdit=EDIT.replace("Incremental compilation completed", "fallback")), NEW),
            (dict(HistoryEdit=EDIT.replace("sample#HISTORY", "sample#OTHER")), NEW),
            (dict(History=EDIT), NEW), (dict(HistoryClean=EDIT), NEW),
            (dict(initial=NEW), NEW), (dict(clean=STALE), STALE), (dict(), OLD),
        ):
            with self.subTest(changes=changes, runtime=runtime), self.assertRaises(SampleError):
                audit.observations(NAME, runtime, logs() | changes, False)

    def test_control_must_rebuild_both_outputs_because_the_ancestor_changed(self):
        tagged = EDIT.replace("Canary.kt]", "Canary.kt, IndexedLeaf.kt, Query.kt]")
        inputs = logs() | dict(HistoryEdit=tagged)
        with self.assertRaises(SampleError):
            validate(logs(), NEW, audit.sample, True)
        with self.assertRaises(SampleError):
            validate(inputs, NEW, audit.sample, True)
        for file in ("IndexedLeaf.kt", "Query.kt"):
            inputs["HistoryEdit"] += f"IC-MSG: /src/{file} is marked dirty: dirty member sample.Ancestor#<SAM-CONSTRUCTOR>\n"
        validate(inputs, NEW, audit.sample, True)
        validate(logs(), STALE, audit.sample, True)
        with self.assertRaises(SampleError):
            validate(inputs | dict(HistoryEdit=inputs["HistoryEdit"].replace("Query.kt]", "Query.ktx]")),
                     STALE, audit.sample, True)
