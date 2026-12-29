import unittest

import compiler_audit as audit
from compiler_profile_diagnostics import emitted, observations
from compiler_mutation.runner import SampleError
from compiler_profile_inputs import PROFILES, source_hashes, units
from compiler_profile_history import validate
from compiler_profile_routes import passes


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
