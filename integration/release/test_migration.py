"""Prevent misleading upgrade evidence and unusable copy-paste instructions."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from . import KOTLIN, ROOT, VERSION, migration
from .migration import executions
from .site import examples


class UpgradeTest(unittest.TestCase):
    def test_both_mixed_producers_are_rejected_before_upgrade(self):
        actual = []

        def replay(project, log, *tasks, failure=None):
            if log.name == "upgrade.log":
                raise InterruptedError
            if log.name == "mixed-runtime.log":
                return f"> Task :compileKotlin FAILED\nReflekt index format mismatch. {failure}\n"
            if project.name == "domain":
                actual.append(("publish", *tasks[:2]))
                return ""
            if failure:
                actual.append((failure, *tasks))
                return "".join(f"> Task :{task} FAILED\nReflekt index format mismatch. {failure}\n"
                               for task in ("run", "linked"))
            return "".join(f"> Task :{task}\nmigration OK true false\n" for task in ("run", "linked"))

        with tempfile.TemporaryDirectory() as work, patch.object(migration, "gradle", replay):
            root = Path(work)
            area = root / f"migration-{KOTLIN[0]}"
            old, new = root / "old", root / "new"
            with self.assertRaises(InterruptedError):
                migration.migrate(root, KOTLIN[0], 29, old, new)
            before, after = f"-Pproducer={area / 'before'}", f"-Pproducer={area / 'after'}"
            launch = ("clean", "run", "linked", "--continue", "--no-parallel")
            self.assertEqual([
                ("publish", f"-Prepository={old}", before),
                ("Expected 29, found 28.", f"-Prepository={new}", before, *launch),
                ("publish", f"-Prepository={new}", after),
                ("Expected 28, found 29.", f"-Prepository={old}", after, *launch),
            ], actual)

    def test_each_application_launch_must_report_the_expected_failure(self):
        header = "> Task :run FAILED\nReflekt index format mismatch. Expected 29, found 28.\n"
        executions(header + "> Task :linked FAILED\nReflekt index format mismatch. Expected 29, found 28.\n", "Expected 29, found 28.", failed=True)
        with self.assertRaisesRegex(AssertionError, "linked"):
            executions(header + "Expected 29, found 28.\n> Task :linked FAILED\nLinkageError\n",
                       "Expected 29, found 28.", failed=True)
        with self.assertRaisesRegex(AssertionError, "run"):
            executions(header + "> Task :linked FAILED\nReflekt index format mismatch. Expected 28, found 29.\n",
                       "Expected 28, found 29.", failed=True)
        with self.assertRaisesRegex(AssertionError, "escaped"):
            executions("migration OK true false\n" + header + header.replace(":run", ":linked"),
                       "Expected 29, found 28.", failed=True)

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
