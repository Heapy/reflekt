"""Faults in candidate builds must not erase the first counterexample."""
from contextlib import redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import runpy
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from replay import arguments
from .edits import State
from .oracle import Difference, compare_outputs, contents, inventory, save_diff

DRIVER = runpy.run_path(str(Path(__file__).parents[1] / "stateful.py"))
Failure = DRIVER["Failure"]


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        (self.root / "build").mkdir()

    def test_duplicate_entries_are_rejected_but_each_instance_can_be_inspected(self):
        with ZipFile(self.root / "ic.zip", "w") as archive:
            archive.writestr("api/A.class", b"before")
        with ZipFile(self.root / "fresh.zip", "w") as archive:
            archive.writestr("api/A.class", b"first")
            with self.assertWarns(UserWarning):
                archive.writestr("api/A.class", b"second")
        with self.assertRaisesRegex(Difference, "duplicate output") as failed:
            contents(self.root, "fresh")
        save_diff(self.root, failed.exception)
        raw = (self.root / "raw.patch").read_text()
        for content in [b"before", b"first", b"second"]:
            self.assertIn(content.hex(), raw)
        self.assertIn("api/A.class", (self.root / "difference.patch").read_text())

    def test_a_replacement_with_the_same_path_is_not_the_retained_provider(self):
        provider = "app/build/routes/ReflektIndex_" + "a" * 24 + ".class"
        with ZipFile(self.root / "old.zip", "w") as archive:
            archive.writestr(provider, b"prior")
        previous = inventory(self.root, "old")
        with ZipFile(self.root / "fresh.zip", "w") as archive:
            archive.writestr("app/build/Other.class", b"unrelated")
        for content, check in ((b"prior", "retained provider"), (b"other", "changed obsolete provider")):
            with ZipFile(self.root / "ic.zip", "w") as archive:
                archive.writestr(provider, content)
            with self.subTest(content=content):
                with self.assertRaises(Difference) as failure:
                    compare_outputs(self.root, State(), previous)
                self.assertEqual(check, failure.exception.check)

    def test_reduction_cannot_switch_class_or_diagnostic_or_drop_one_of_two_defects(self):
        def signature(before, after):
            return Failure([{"op": "rename"}], Difference("bytecode", before, after), self.root, []).signature

        first = signature({"A": "a"}, {"A": "b"})
        self.assertNotEqual(first, signature({"B": "a"}, {"B": "b"}))
        self.assertNotEqual(first, signature({"A": "a"}, {"A": "b", "B": "c"}))
        self.assertEqual(first, signature({"A": "a", "C": "c"}, {"A": "b", "C": "c"}))
        self.assertNotEqual(signature([], ["A.kt:16 missing"]), signature([], ["B.kt:16 missing"]))
        self.assertNotEqual(signature({"A": "a"}, {}), signature({}, {"A": "a"}))

    def fail_probe(self, during_reduction):
        histories = []

        def run(work, fixture, kotlin, passes, edits):
            histories.append(edits)
            if during_reduction and len(histories) == 1:
                return Failure(edits, Difference("providers", ["A"], ["B"]), work, [])
            raise RuntimeError("Missing fresh Kotlin report")

        main = DRIVER["main"]
        with patch.dict(main.__globals__, ROOT=self.root, run=run, kotlin_toolchain=lambda *_: None), \
                patch.object(sys, "argv", ["stateful.py", "--prove"]), \
                redirect_stderr(io.StringIO()), redirect_stdout(io.StringIO()), \
                self.assertRaisesRegex(RuntimeError, "Missing fresh Kotlin report"):
            main()
        folder, = (self.root / "build").glob("stateful-*")
        path = folder / "replay/original/manifest.json"
        self.assertEqual(arguments(path)[1], "integration/stateful.py")
        self.assertEqual(histories[0], json.loads(path.read_text())["edits"])
        return (path.parent / "actual.txt").read_text()

    def test_failure_is_replayable_even_when_reduction_crashes(self):
        self.assertEqual(["B"], json.loads(self.fail_probe(True)))

    def test_driver_fault_preserves_input_history_before_any_reduction(self):
        self.assertIn("Missing fresh Kotlin report", self.fail_probe(False))
