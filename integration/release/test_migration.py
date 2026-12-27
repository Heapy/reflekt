"""Prevent misleading upgrade evidence and unusable copy-paste instructions."""
from pathlib import Path
import tempfile
import unittest

from . import ROOT, VERSION
from .migration import executions
from .site import examples


class UpgradeTest(unittest.TestCase):
    def test_each_application_launch_must_report_the_expected_failure(self):
        header = "> Task :run FAILED\nReflekt index format mismatch. Expected 27, found 26.\n"
        executions(header + "> Task :linked FAILED\nReflekt index format mismatch. Expected 27, found 26.\n", "Expected 27, found 26.", failed=True)
        with self.assertRaisesRegex(AssertionError, "linked"):
            executions(header + "Expected 27, found 26.\n> Task :linked FAILED\nLinkageError\n",
                       "Expected 27, found 26.", failed=True)

    def test_public_preview_and_rebuild_commands_must_not_silently_change(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        pages = Path(temp.name)
        for page in ("index", "operations", "migration", "performance"):
            file = page + ".html"
            (pages / file).write_bytes((ROOT / "docs" / file).read_bytes())
        examples(pages=pages)
        preview = f'"{VERSION.removesuffix("-SNAPSHOT")}"'
        for page, before, after in (
            ("index", preview, f'"{VERSION}"'),
            ("migration", "./gradlew clean build", "./gradlew-broken clean build"),
            ("migration", "clean build --refresh-dependencies", "build"),
        ):
            with self.subTest(page=page, change=after):
                file = pages / (page + ".html")
                original = file.read_text()
                self.assertIn(before, original)
                file.write_text(original.replace(before, after))
                try:
                    with self.assertRaises(AssertionError):
                        examples(pages=pages)
                finally:
                    file.write_text(original)
