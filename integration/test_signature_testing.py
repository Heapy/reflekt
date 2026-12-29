from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from fuzz.observations import compare
from signatures.experiment import paired, split, summary
from signatures.runner import extraction_skip, transcript, verify_routes
from compiler_mutation.plan import VERSIONS


class SignatureTesting(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def test_projection_fault_and_missing_output(self):
        ref = "observe\tp5\toutput\ts17:Array<OUT:String>\t\t\t\n"
        bad = ref.replace("OUT", "INVARIANT").replace("s17", "s23")
        actual = transcript(self.root, VERSIONS[0], bad, ref)
        difference, = compare(ref.splitlines(), actual)
        self.assertEqual((difference.key, difference.operation), ("p5", "output"))
        self.assertIn("INVARIANT", difference.actual)
        for output in ("", ref * 2, ref.replace("output", "input")):
            with self.assertRaisesRegex(ValueError, "Missing"):
                transcript(self.root, VERSIONS[0], output, ref)

    def test_extraction_rejects_an_internal_parent(self):
        self.assertIn("Java", extraction_skip(self.root))
        parent = self.root / "p5/Parent.kt"
        parent.parent.mkdir()
        parent.write_text("open class Parent<T> {\n}")
        self.assertIsNone(extraction_skip(self.root))
        parent.write_text("internal open class Parent<T> {\n}")
        self.assertIn("public", extraction_skip(self.root))

    def test_report_cannot_substitute_a_different_operation_for_invocation(self):
        (self.root / "Full1.kt").write_text('observe("p1", "invoke")')
        log = ("info: reflekt compilation report: calls=1 constants=0 direct=0 standard=0 "
               "indexed=1 fallback=0 unsupported=0 supportedCoverage=100.0%\n"
               "Full1.kt:1:1: info: reflekt decision 1 "
               "KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|members|0||kotlin.collections.Collection|false "
               "Indexed risk=true\n"
               "Full1.kt:1:1: info: reflekt REPORT: members (indexed operation may require JVM fallback)")
        with self.assertRaisesRegex(ValueError, "Missing provider"):
            verify_routes(self.root, log, [])
        with self.assertRaisesRegex(ValueError, "Wrong inherited signature path"):
            verify_routes(self.root, log, ["generated.p1.ReflektIndex_test"])

    def test_reference_requires_independent_invocation(self):
        (self.root / "Full1.kt").write_text('observe("p1", "direct")\nobserve("p1", "invoke")')
        ref = "observe\tp1\tdirect\t1\t\t\t\nobserve\tp1\tinvoke\t2\t\t\t\n"
        with self.assertRaisesRegex(ValueError, "dispatch"):
            transcript(self.root, VERSIONS[0], ref)

    def test_held_out_sites_do_not_drive_selection(self):
        statuses = dict(a="survived", b="survived", c="value_change", d="value_change",
                        e="uncovered", f="compiler_error")
        rows = {v: {k: dict(status=s) for k, s in statuses.items()} for v in VERSIONS}
        groups, train, test = split(rows, statuses)
        self.assertEqual(groups["f"], "inconclusive")
        self.assertEqual(set(train), {"a", "c", "e"})
        self.assertEqual(set(test), {"b", "d"})
        rows[VERSIONS[0]]["a"] = dict(status="value_change")
        self.assertEqual(paired({v: rows[v]["a"] for v in VERSIONS}), "inconclusive")

    def test_timeouts_and_lost_sites_are_distinct(self):
        baseline = dict(a="survived", b="value_change", c="value_change", d="uncovered")
        rows = {k: dict(status=s, reached={v: True for v in VERSIONS})
                for k, s in dict(a="value_change", b="budget", c="survived", d="survived").items()}
        report = summary(baseline, rows, dict(compilation_cpu=4, compilation_seconds=3), 2)
        self.assertFalse(report["within_budget"])
        self.assertEqual(report["unresolved"], ["b"])
        self.assertEqual(report["newly_reached"], ["d"])
        self.assertEqual(report["new"], ["a"])
        self.assertEqual(report["lost"], ["c"])
