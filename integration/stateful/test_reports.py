"""Distilled KGP compile iterations from the stateful consumer, including deletion-only rounds."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from .oracle import Difference, check_report


class InvalidationReportTest(unittest.TestCase):
    def check(self, rows, *, edited="Main.kt", header="Compile iteration", duplicate=False, more=""):
        report = []
        log = []
        sources = {}
        for module, name in (("app", edited), ("api", "Contract.kt")):
            prefix = module + "/src/main/kotlin/"
            sources[prefix + name] = "digest"
            for side in ("ic", "fresh"):
                task = f":{side}:{module}:compileKotlin"
                section = f"Task '{task}' finished in 0.1 s\n"
                skipped = side == "ic" and module == "api"
                log.append("> Task " + task + (" UP-TO-DATE" if skipped else ""))
                if not skipped:
                    section += f"Compilation log for task '{task}':\n"
                    if side == "fresh":
                        section += ("  Non-incremental compilation will be performed: Unknown inputs changes\n"
                                    f"  Compile iteration:\n    fresh/{prefix}{name}\n")
                    else:
                        section += f"  {header}:\n" + "".join(f"    {path}\n" for path in rows)
                        section += more + "  Incremental compilation completed\n"
                        if duplicate:
                            report.append(section.replace("Main.kt", "Unrelated.kt"))
                report.append(section)
        with TemporaryDirectory() as work:
            folder = Path(work)
            (folder / "kotlin.txt").write_text("".join(report))
            (folder / "sources.json").write_text(json.dumps(sources))
            dirty = ["app/" + edited] if rows else []
            check_report(folder, "\n".join(log), dirty, recovery=False, deletion=not rows)

    def test_valid_paths_with_spaces_and_empty_deletion_rounds(self):
        self.check([])
        self.check(["ic/app/src/main/kotlin/My Unit.kt <- dirty member api#Value"], edited="My Unit.kt")

    def test_unrelated_sources_cannot_disappear_from_the_set(self):
        main = "ic/app/src/main/kotlin/Main.kt <- was modified since last time"
        self.check([main])
        for extra in ("ic/app/src/main/kotlin/Unrelated.kt", "ic/app/src/main/kotlin/Unexpected unit.kt",
                      "stray/Unexpected.kt", "ic/api/src/main/kotlin/Contract.kt"):
            with self.subTest(extra=extra), self.assertRaisesRegex(Difference, ":ic:app:compileKotlin"):
                self.check([main, extra])

    def test_each_executed_task_needs_unambiguous_iteration_evidence(self):
        for options in ({"duplicate": True}, {"header": "Source changes"}):
            with self.subTest(options=options), self.assertRaisesRegex(Difference, ":ic:app:compileKotlin"):
                self.check(["ic/app/src/main/kotlin/Main.kt"], **options)
        with self.assertRaisesRegex(Difference, ":ic:app:compileKotlin"):
            self.check([], header="Source changes")

    def test_multiple_iterations_can_compile_one_file_but_must_be_accounted_for(self):
        main = "ic/app/src/main/kotlin/Main.kt"
        second = f"  Compile iteration:\n    {main}\n  Total compiler iteration: 2\n"
        self.check([main], more=second)
        with self.assertRaisesRegex(Difference, ":ic:app:compileKotlin"):
            self.check([main], more=second.replace("Compile iteration", "Omitted iteration"))

    def test_an_extra_file_outside_the_iteration_is_still_bad_evidence(self):
        main = "ic/app/src/main/kotlin/Main.kt"
        detached = "  Using Kotlin home directory <no_path>\n    ic/app/src/main/kotlin/Unexpected.kt\n"
        with self.assertRaisesRegex(Difference, ":ic:app:compileKotlin"):
            self.check([main], more=detached)
