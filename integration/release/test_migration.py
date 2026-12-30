"""Prevent misleading upgrade evidence and unusable copy-paste instructions."""
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch

from . import KOTLIN, ROOT, VERSION, migration
from .migration import executions
from .site import examples


def mismatch(reason):
    return ('Exception in thread "main" java.lang.IllegalArgumentException: '
            f'Reflekt index format mismatch in domain.Directory. {reason} '
            'Align the compiler plugin and runtime, then rebuild all indexed modules.\n')


class UpgradeTest(unittest.TestCase):
    def test_rebuild_guide_leads_with_the_current_index_format(self):
        current = migration.index_format((ROOT / migration.FORMAT).read_text())
        guide = (ROOT / "docs/migration.html").read_text()
        formats = re.findall(r"Format (\d+) ", guide)
        self.assertEqual(formats[:1], [str(current)], "Update the migration guide with the index ABI")

    def test_both_mixed_producers_and_compiler_classpaths_are_rejected_before_upgrade(self):
        actual = []
        diagnostics = set()

        def replay(project, log, *tasks, failure=None):
            profiles = [arg for arg in tasks if arg.startswith("-Dorg.gradle.jvmargs=")]
            self.assertEqual(len(profiles), int(failure is not None))
            if profiles:
                diagnostics.add(profiles[0])
                tasks = tuple(arg for arg in tasks if arg != profiles[0])
            if log.name == "upgrade.log":
                raise InterruptedError
            if tasks[-1] == "compileKotlin":
                actual.append((failure, *tasks))
                return f"> Task :compileKotlin FAILED\ne: Reflekt index format mismatch in compile classpath. {failure}\n"
            if project.name == "domain":
                actual.append(("publish", *tasks[:2]))
                return ""
            if failure:
                actual.append((failure, *tasks))
                return "".join(f"> Task :{task} FAILED\n{mismatch(failure)}"
                               for task in ("run", "linked"))
            return "".join(f"> Task :{task}\nmigration OK true false loaded=1\n" for task in ("run", "linked"))

        with tempfile.TemporaryDirectory() as work, patch.object(migration, "gradle", replay):
            root = Path(work)
            area = root / f"migration-{KOTLIN[0]}"
            old, new = root / "old", root / "new"
            with self.assertRaises(InterruptedError):
                migration.migrate(root, KOTLIN[0], 29, old, new)
            self.assertEqual(len(diagnostics), 1)
            profile = diagnostics.pop()
            self.assertIn("-XX:MaxMetaspaceSize=512m", profile)
            self.assertIn((area / "failures").resolve().as_posix(), profile)
            before, after = f"-Pproducer={area / 'before'}", f"-Pproducer={area / 'after'}"
            launch = ("clean", "run", "linked", "--continue", "--no-parallel")
            self.assertEqual([
                ("publish", f"-Prepository={old}", before),
                ("Expected 29, found 28.", f"-Prepository={new}", before, *launch),
                ("publish", f"-Prepository={new}", after),
                ("Expected 28, found 29.", f"-Prepository={old}", after, *launch),
                ("Expected 29, found 28.", f"-Prepository={new}", after,
                 f"-PcoreRepository={old}", "clean", "compileKotlin"),
                ("Expected 28, found 29.", f"-Prepository={old}", before,
                 f"-PcoreRepository={new}", "clean", "compileKotlin"),
            ], actual)

    def test_runtime_diagnostic_must_come_from_the_failed_compiler(self):
        reason = "Expected 29, found 28."
        header = "> Task :compileKotlin FAILED\n"
        marker = f"e: Reflekt index format mismatch in compile classpath. {reason}"
        migration.compiler_failure(header + marker + " Rebuild all modules.\n", reason)
        migration.compiler_failure(f"> Task :compileKotlin\n{marker}\n\n" + header, reason)
        for output in (
            header + marker.replace(reason, "Expected 28, found 29.") + "\n" + reason,
            header + marker.replace("compile classpath", "domain.User"),
            header + f"e: unresolved reference\nFAILURE: {marker}",
            header + "> Task :other FAILED\n" + marker,
            f"> Task :compileKotlin\n{marker}\n> Task :other FAILED\n" + header,
            f"> Task :compileKotlin\n{marker}\n",
            header + marker + "\ne: Internal compiler error",
            header + marker + "\ne: unrelated error",
        ):
            with self.subTest(output=output), self.assertRaisesRegex(AssertionError, "compiler"):
                migration.compiler_failure(output, reason)

    def test_each_application_launch_must_report_the_expected_failure(self):
        reason = "Expected 29, found 28."
        header = "> Task :run FAILED\n" + mismatch(reason)
        executions(header + header.replace(":run", ":linked"), reason, failed=True)
        split = "> Task :run\n" + mismatch(reason) + "> Task :run FAILED\n"
        executions(split + split.replace(":run", ":linked"), reason, failed=True)
        with self.assertRaisesRegex(AssertionError, "linked"):
            executions(header + "Expected 29, found 28.\n> Task :linked FAILED\nLinkageError\n",
                       "Expected 29, found 28.", failed=True)
        with self.assertRaisesRegex(AssertionError, "run"):
            executions(header + "> Task :linked FAILED\n" + mismatch("Expected 28, found 29."),
                       "Expected 28, found 29.", failed=True)
        with self.assertRaisesRegex(AssertionError, "escaped"):
            executions("migration OK true false\n" + header + header.replace(":run", ":linked"),
                       "Expected 29, found 28.", failed=True)

    def test_format_diagnostic_must_be_the_primary_failure_and_explain_recovery(self):
        reason = "Expected 42, found 43."
        diagnostic = mismatch(reason)
        linkage = 'Exception in thread "main" java.lang.NoClassDefFoundError: io/heapy/reflekt/invocation/TripleInvoker\n'
        for error in (linkage + diagnostic.replace('Exception in thread "main"', '    Suppressed:'),
                      linkage + diagnostic, diagnostic.split(" Align")[0] + "\n"):
            with self.subTest(error=error), self.assertRaisesRegex(AssertionError, "linked"):
                executions("> Task :run FAILED\n" + diagnostic + "> Task :linked FAILED\n" + error,
                           reason, failed=True)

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
