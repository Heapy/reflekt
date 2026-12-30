import csv
import re
import subprocess
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch
import xml.etree.ElementTree as ET

from mutation import (COMPILER_SEEDS, CORE, CORE_SEEDS, JAVA, OPTIMIZATION_SEEDS, ROOT, SEED_GROUPS, Seed,
                      areas, call_sites, check_incremental, compiler_outcome, coverage_route, gradle, junit_outcome,
                      pit_rows, report, reviewed, score)


class MutationProcessTest(TestCase):
    def test_only_the_full_pit_process_has_a_campaign_deadline_and_timeouts_still_fail(self):
        for task, seconds in ((":reflekt-core:pitMutation", 45 * 60), (":reflekt-core:test", 600)):
            with self.subTest(task=task), TemporaryDirectory() as work:
                root = Path(work)
                with patch("mutation.subprocess.run", side_effect=subprocess.TimeoutExpired(task, seconds)) as launch:
                    with self.assertRaises(subprocess.TimeoutExpired):
                        gradle(root, root / "run.log", task, offline=True)
                    self.assertEqual(launch.call_args.kwargs["timeout"], seconds)
                    self.assertEqual(launch.call_count, 1)


class SeedEvidenceTest(TestCase):
    def test_every_seeded_core_witness_is_a_named_test_in_its_reported_suite(self):
        for seed in CORE_SEEDS:
            owner, method = seed.test.split(".")
            with self.subTest(seed=seed.code, test=seed.test):
                source = (ROOT / "core/src/test/kotlin/io/heapy/reflekt" / f"{owner}.kt").read_text()
                self.assertIn(f"class {owner}", source)
                self.assertRegex(source, rf"@Test\s+fun {method}\(\)")

    def test_seed_anchors_match_checked_in_production_sources(self):
        for seed in (*CORE_SEEDS, *COMPILER_SEEDS):
            with self.subTest(seed=seed.code), TemporaryDirectory() as temp:
                fixture = Path(temp)
                source = fixture / seed.path
                source.parent.mkdir(parents=True)
                original = (ROOT / seed.path).read_text()
                source.write_text(original)
                line = seed.inject(fixture)
                self.assertEqual(source.read_text(), original.replace(seed.before, seed.after))
                self.assertGreater(line, 0)

    def test_independent_groups_cover_each_seed_and_optional_pass_once(self):
        names = [s.code for group in SEED_GROUPS.values() for s in group]
        self.assertCountEqual(names, [s.code for s in (*CORE_SEEDS, *COMPILER_SEEDS)])
        self.assertEqual(len(names), len(set(names)))
        self.assertTrue({"misrecognize-final", "unsupported-as-fallback", "swap-arguments",
                         "double-receiver", "omit-lookup", "omit-ancestor"} <=
                        {seed.code for seed in SEED_GROUPS["compiler"]})
        self.assertEqual(len(COMPILER_SEEDS), len({s.test for s in COMPILER_SEEDS}))
        passes = (ROOT / "compiler/shared/io/heapy/reflekt/Optimization.kt").read_text()
        self.assertCountEqual([s.optimization for s in OPTIMIZATION_SEEDS],
                              re.findall(r"^    ([A-Z][A-Z0-9_]*),?$", passes, re.M))
        consumer = (ROOT / "integration/mutation/consumer/src/main/kotlin/Query.kt").read_text()
        for seed in COMPILER_SEEDS:
            with self.subTest(seed=seed.code):
                self.assertIn(f'"{seed.test}" -> {seed.test}(', consumer)
                self.assertTrue(seed.expected and seed.altered)
                self.assertNotEqual(seed.expected, seed.altered)

    def test_report_witness_requires_matching_decisions_signature_totals_and_exact_sites(self):
        report = """i: Reflekt compilation report: calls=2 constants=0 direct=0 standard=0 indexed=0 fallback=0 unsupported=2 supportedCoverage=0.0%
i: Query.kt:30:36 Reflekt decision 1 JAVA|java.lang.Class|java.lang.Class|FUNCTION|getDeclaredMethod|0|kotlin.String,kotlin.Array...|java.lang.reflect.Method|false Unsupported risk=true
i: Query.kt:30:36 Reflekt REPORT: getDeclaredMethod (unsupported operation requires JVM reflection)
i: Query.kt:31:19 Reflekt decision 2 JAVA|java.lang.reflect.Method|java.lang.reflect.Method|FUNCTION|getName|0||kotlin.String|false Unsupported risk=true
i: Query.kt:31:19 Reflekt REPORT: getName (unsupported operation requires JVM reflection)
"""
        changed = (report.replace("Unsupported", "Fallback")
                   .replace("fallback=0 unsupported=2", "fallback=2 unsupported=0")
                   .replace("unsupported operation requires JVM reflection", "reflection rewriting is disabled"))
        self.assertEqual(coverage_route(report), "Unsupported")
        self.assertEqual(coverage_route(changed), "Fallback")
        for log in (report.replace("unsupported=2", "unsupported=1"),
                    report.replace("kotlin.Array...", "kotlin.Array"),
                    report.replace("Query.kt", "Other.kt"), report.replace("risk=true", "risk=false", 1),
                    report.replace("31:19 Reflekt REPORT", "31:18 Reflekt REPORT"),
                    report.replace("REPORT: getName", "REPORT: name"),
                    report.replace("Unsupported", "Fallback", 1).replace("fallback=0 unsupported=2", "fallback=1 unsupported=1"),
                    report + report.splitlines()[-1], report.rstrip().rsplit("\n", 1)[0],
                    changed.replace("reflection rewriting is disabled", "unexpected reason")):
            with self.subTest(log=log), self.assertRaises(ValueError):
                coverage_route(log)

    def test_injection_requires_one_exact_change(self):
        with TemporaryDirectory() as tmp:
            trial = Seed("change", "Test.kt", "old", "new", "test")
            source = Path(tmp) / trial.path
            for text in ("missing", "old old"):
                source.write_text(text)
                with self.assertRaises(ValueError):
                    trial.inject(Path(tmp))
                self.assertEqual(source.read_text(), text)
            source.write_text("first\nold")
            self.assertEqual(trial.inject(Path(tmp)), 2)
            self.assertEqual(source.read_text(), "first\nnew")

    def test_witness_must_be_the_named_junit_assertion(self):
        test = "AccessTest.revoke"
        xml = """<testsuite tests="1" failures="1" errors="0" skipped="0">
        <testcase classname="io.heapy.reflekt.AccessTest" name="revoke()">
        <failure type="org.opentest4j.AssertionFailedError">at io.heapy.reflekt.AccessTest.revoke(AccessTest.kt:9)</failure>
        </testcase></testsuite>"""
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "TEST.xml"
            path.write_text(xml)
            self.assertEqual(junit_outcome(path, test, 1), "killed")
            with self.assertRaises(ValueError):
                junit_outcome(path, test, 0)
            for entry in ("AccessTest", "revoke()", 'tests="1', 'skipped="0',
                          "org.opentest4j.AssertionFailedError", ".revoke("):
                path.write_text(xml.replace(entry, entry + "unexpected"))
                with self.subTest(entry=entry), self.assertRaises(ValueError):
                    junit_outcome(path, test, 1)

    def test_compiler_failure_or_unrelated_exception_never_kills_a_seed(self):
        stack = ('Exception in thread "main" java.lang.AssertionError: slots expected x,y got y,x\n'
                 '\tat query.QueryKt.main(Query.kt:20)')
        self.assertEqual(compiler_outcome(stack, 1, "slots", "x,y", "y,x"), "killed")
        self.assertEqual(compiler_outcome("PASS slots x,y", 0, "slots", "x,y", "y,x"), "survived")
        for log in ("Compilation failed", "PASS slots x,y", stack.replace("slots", "unrelated"),
                    stack.replace("y,x", "unknown"), stack.replace("AssertionError", "LinkageError"),
                    stack.replace("QueryKt", "SomeOtherClass"), stack.replace("Query.kt:20", "Query.kt:0"),
                    stack.replace("Query.kt:20", "Query.kt:unknown"), stack + "\nCaused by: java.lang.LinkageError"):
            with self.subTest(log=log), self.assertRaises(ValueError):
                compiler_outcome(log, 1, "slots", "x,y", "y,x")

        # Disabled-pass and clean IC rebuilds must return the original result.
        with self.assertRaises(ValueError):
            compiler_outcome(stack, 1, "slots", "x,y", "")

    def test_incremental_rebuild_must_explain_the_observed_state(self):
        missed = "    src/main/kotlin/External.kt <- modified\n  Incremental compilation completed\n"
        complete = missed + "    src/main/kotlin/Query.kt <- dirty member sample.External#<SAM-CONSTRUCTOR>\n"
        check_incremental(missed, "killed")
        check_incremental(complete, "survived")
        for bad in (complete, missed + "Non-incremental compilation", missed + "    src/main/kotlin/Tuple.kt\n",
                    missed.replace("completed", "failed")):
            with self.subTest(report=bad), self.assertRaises(ValueError):
                check_incremental(bad, "killed")

    def test_java_intermediate_requires_both_literal_and_index_dependencies_on_the_kotlin_root(self):
        seed = next(s for s in COMPILER_SEEDS if s.code == "omit-ancestor")
        missed = "    src/main/kotlin/Ancestor.kt <- modified\n  Incremental compilation completed\n"
        literal = "    src/main/kotlin/Query.kt <- dirty member sample.Ancestor#<SAM-CONSTRUCTOR>\n"
        indexed = literal.replace("Query.kt", "IndexedLeaf.kt")
        complete = missed + literal + indexed
        check_incremental(missed, "killed", seed)
        check_incremental(complete, "survived", seed)
        for invalid in (missed, missed + literal, missed + indexed, complete.replace("sample.Ancestor", "sample.Bridge"),
                        complete + "    src/main/kotlin/LiteralLeaf.kt <- modified\n",
                        complete + "Non-incremental compilation"):
            with self.subTest(report=invalid), self.assertRaises(ValueError):
                check_incremental(invalid, "survived", seed)
        for invalid in (complete, missed + indexed, missed + literal, missed.replace("Ancestor", "External")):
            with self.subTest(report=invalid), self.assertRaises(ValueError):
                check_incremental(invalid, "killed", seed)


class PitEvidenceTest(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for module, name in (("src/main/kotlin", "Relation.kt"), ("build/classes/kotlin/main", "Relation.class")):
            path = self.root / "core" / module / "io/heapy/reflekt/types" / name
            path.parent.mkdir(parents=True)
            path.write_text("class Relation\n")
        self.xml = self.root / "mutations.xml"
        self.data = ET.Element("mutations")

    def add(self, status, index):
        detected = str(status in ("TIMED_OUT", "KILLED")).lower()
        ran = int(status in ("KILLED", "SURVIVED"))
        row = ET.SubElement(self.data, "mutation", status=status, detected=detected, numberOfTestsRun=str(ran))
        for k, v in {"mutatedClass": "io.heapy.reflekt.types.Relation", "sourceFile": "Relation.kt", "lineNumber": "1",
                     "mutator": "Negate", "mutatedMethod": "subtype", "methodDescription": "()Z",
                     "killingTest": "TypeTest" if status == "KILLED" else "", "description": "changed predicate"}.items():
            ET.SubElement(row, k).text = v
        ET.SubElement(ET.SubElement(row, "indexes"), "index").text = str(index)
        return row

    def rows(self, generated, detected):
        ET.ElementTree(self.data).write(self.xml)
        return pit_rows(self.xml, f">> Generated {generated} mutations Killed {detected} (50%)", self.root)

    def test_reconciles_real_xml_outcomes_and_keeps_uncovered_and_timeout_in_denominator(self):
        for index, status in enumerate(("KILLED", "SURVIVED", "NO_COVERAGE", "TIMED_OUT", "RUN_ERROR")):
            self.add(status, index)
        rows = self.rows(5, 2)
        self.assertEqual(score(rows), dict(total=5, denominator=5, target=None, killed=1, survived=1,
                                           uncovered=1, timed_out=1, equivalent=0, error=1))
        ids = {row["status"]: row["id"] for row in rows}
        decision = dict(id=ids["survived"], reason="Both branches return the same value.")
        for invalid in (dict(id="stale", reason="reason"), dict(id=ids["survived"], reason=" "),
                        dict(id=ids["uncovered"], reason="uncovered")):
            with self.assertRaises(ValueError):
                reviewed(rows, [invalid])
        reviewed(rows, [decision])
        self.assertEqual(score(rows)["denominator"], 4)
        with self.assertRaises(ValueError):
            reviewed(rows, [decision])

    def test_rejects_duplicate_partial_and_inconsistent_reports(self):
        row = self.add("KILLED", 1)
        for fake in ((2, 1), (1, 0)):
            with self.assertRaises(ValueError):
                self.rows(*fake)
        for field, value in (("killingTest", ""), ("sourceFile", "../Relation.kt"),
                             ("mutatedClass", "io.heapy.reflekt.types.TestDouble"), ("lineNumber", "0")):
            old = row.findtext(field)
            row.find(field).text = value
            with self.assertRaises(ValueError):
                self.rows(1, 1)
            row.find(field).text = old
        self.add("KILLED", 1)
        with self.assertRaises(ValueError):
            self.rows(2, 2)

    def test_inline_bytecode_uses_kotlin_debug_call_sites(self):
        data = "*S KotlinDebug\n  *F\n  + 1 Relation.kt\n  io/Relation\n  *L\n  12#1:88,2\n  21#1:90\n  *E"
        self.assertEqual(call_sites(data, "Relation.kt"), {88: 12, 89: 12, 90: 21})
        for bad in (data.replace("KotlinDebug", "Kotlin"), data.replace("90", "89"), data.replace("#1", "#2")):
            with self.assertRaises(ValueError):
                call_sites(bad, "Relation.kt")

    def test_inlined_initializer_keeps_the_caller_file_and_exact_line(self):
        row = self.add("SURVIVED", 0)
        owner = "Holder$special$$inlined$initialize$1"
        row.find("mutatedClass").text = "io.heapy.reflekt.types." + owner
        row.find("lineNumber").text = "4"
        folder = self.root / CORE / "types"
        (folder / "Holder.kt").write_text("class Holder {\n    val key =\n        initialize()\n}\n")
        classes = self.root / "core/build/classes/kotlin/main/io/heapy/reflekt/types"
        (classes / (owner + ".class")).touch()
        data = ("SourceDebugExtension:\n  SMAP\n  Relation.kt\n  Kotlin\n  *S Kotlin\n  *F\n"
                "  + 1 Relation.kt\n  io/heapy/reflekt/types/Relation$initialize$1\n"
                "  + 2 Holder.kt\n  io/heapy/reflekt/types/Holder\n  *L\n"
                "  1#1,2:1\n  2#2,2:3\n  *E\n")
        with patch("mutation.subprocess.run") as javap:
            javap.return_value.stdout = data
            result, = self.rows(1, 0)
            self.assertEqual((result["path"], result["line"], result["bytecode_line"], result["status"]),
                             (CORE + "types/Holder.kt", 3, 4, "survived"))
            for bad in (data.replace("Holder.kt", "Unknown.kt"), data.replace("types/Holder", "types/Other"),
                        data.replace("2#2", "2#3"), data.replace("2#2", "4#2"),
                        data.replace("2#2,2:3", "2#2,2:2"), data.replace("2#2,2:3", "2#2:3")):
                javap.return_value.stdout = bad
                with self.subTest(smap=bad), self.assertRaises(ValueError):
                    self.rows(1, 0)

    def test_java_bridges_and_shared_sources_cannot_disappear_from_the_core_score(self):
        for module, name in (("src/main/java", "Getter.java"), ("build/classes/java/main", "Getter.class")):
            path = self.root / "core" / module / "io/heapy/reflekt/resolution" / name
            path.parent.mkdir(parents=True)
            path.write_text("class Getter {}\n")
        java = self.add("NO_COVERAGE", 1)
        java.find("mutatedClass").text = "io.heapy.reflekt.resolution.Getter"
        java.find("sourceFile").text = "Getter.java"
        rows = self.rows(1, 0)
        self.assertEqual(rows[0]["path"], JAVA + "resolution/Getter.java")
        paths = (CORE + "invocation/ArgumentBinder.kt", CORE + "types/Relation.kt", "shared/Flags.kt")
        rows.extend(dict(status="killed", path=path) for path in paths)
        self.assertEqual(areas(rows, [])["PIT resolution"]["uncovered"], 1)
        for missing in (rows[1:], rows[:-1]):
            with self.assertRaises(ValueError):
                areas(missing, [])

    def test_pit_gates_use_exact_applicable_counts_in_each_overlapping_scope(self):
        types = CORE + "types/Relation.kt"
        binder = CORE + "invocation/ArgumentBinder.kt"
        resolution = JAVA + "resolution/Getter.java"

        def verify(expected, misses, others=40, status="survived"):
            rows = []
            for path, size, missed in zip((types, binder, resolution, "shared/Flags.kt"),
                                          (20, 20, 20, others), misses, strict=True):
                for i in range(size):
                    rows.append(dict(id=str(len(rows)), path=path, line=i + 1, test="", detail={},
                                     status=status if i < missed else "killed"))
            with redirect_stdout(StringIO()):
                self.assertEqual(expected, report(self.root, rows, []))
            return (self.root / "summary.md").read_text()

        exact = verify(0, [1, 1, 2, 6])
        self.assertIn("90% (90/100) | Pass", exact)
        self.assertIn("95% (19/20) | Pass", exact)
        verify(1, [1, 1, 2, 7])
        verify(1, [2, 0, 0, 0], status="uncovered")
        verify(1, [0, 2, 0, 0], status="timed_out")
        verify(1, [0, 0, 3, 0])
        verify(1, [0, 0, 0, 1], status="error")
        reviewed = verify(0, [3, 3, 3, 4], status="equivalent")
        self.assertIn("90% (79/87) | Pass", reviewed)
        verify(1, [0, 0, 20, 0], status="equivalent")
        # 1,800 of 2,001 rounds to 90.0% and falls short.
        rounded = verify(1, [0, 0, 0, 201], others=1941)
        self.assertIn("90.0%", rounded)
        self.assertIn("Below target", rounded)
        self.assertIn("90% (1801/2001) | Below target", rounded)

    def test_seed_gate_does_not_inflate_pit_or_count_one_defect_per_compiler(self):
        seeds = [dict(id=s.code, path=s.path, line=1, test=s.test, status="killed", detail={})
                 for s in (*CORE_SEEDS, *COMPILER_SEEDS)]
        counts = areas([], seeds)
        self.assertEqual(counts["Seeded core"]["total"], 4)
        self.assertEqual(counts["Seeded compiler"]["total"], len(COMPILER_SEEDS))
        self.assertIsNone(counts["Seeded compiler"]["target"])
        for name, group in SEED_GROUPS.items():
            selected = [row for row in seeds if row["id"] in {seed.code for seed in group}]
            key = "Seeded core" if name == "core" else "Seeded compiler"
            self.assertEqual(areas([], selected), {key: score(selected)})
        seeds[-1].update(status="survived", detail={"2.4.21": "killed", "2.5.0": "survived"})
        with redirect_stdout(StringIO()):
            self.assertEqual(report(self.root, [], seeds), 1)
        with (self.root / "unresolved.tsv").open() as stream:
            survivor, = csv.DictReader(stream, delimiter="\t")
        self.assertEqual(survivor["location"], seeds[-1]["path"] + ":1")
