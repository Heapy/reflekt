"""Distilled KGP compile iterations from the stateful consumer, including deletion-only rounds."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from .oracle import Difference, check_report


# Gradle --info can resume this task's output after another worker prints its group.
TASK = ":fresh:api:compileKotlin"
HEADER = f"> Task {TASK}"
START = f"{TASK} (Thread[Execution worker,5,main]) started."
DECISION = f"Task '{TASK}' is not up-to-date because:"
FINISH = "i: Finished executing kotlin compiler using IN_PROCESS strategy"
SWITCH = "> Task :ic:app:processResources NO-SOURCE"
RESUMED = "\n".join((f"Resolve mutations for {START}", START, HEADER, DECISION, SWITCH, HEADER, FINISH))


class InvalidationReportTest(unittest.TestCase):
    def check(self, rows, *, edited="Main.kt", header="Compile iteration", duplicate=False, more="",
              fresh_log=None, fresh_marker=None):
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
                if task == TASK:
                    if fresh_log is not None:
                        log[-1] = fresh_log
                    if fresh_marker is not None:
                        section = section.replace(f"Compilation log for task '{task}':", fresh_marker)
                report.append(section)
        with TemporaryDirectory() as work:
            folder = Path(work)
            (folder / "kotlin.txt").write_text("".join(report))
            (folder / "sources.json").write_text(json.dumps(sources))
            dirty = ["app/" + edited] if rows else []
            check_report(folder, "\n".join(log), dirty, recovery=False, deletion=not rows)
            return json.loads((folder / "invalidation.json").read_text())

    def test_interleaved_output_is_one_execution(self):
        rows = ["ic/app/src/main/kotlin/Main.kt"]
        self.assertEqual(self.check(rows), self.check(rows, fresh_log=RESUMED))

    def test_repeated_headers_require_one_real_start_and_one_execution(self):
        for log in (f"{HEADER}\n{HEADER}", RESUMED.replace(f"\n{START}", ""),
                    RESUMED.replace(SWITCH, ""), f"{RESUMED}\n{SWITCH}\n{RESUMED}",
                    f"{START}\n{START}\n{HEADER}", f"{START}\n{RESUMED}", RESUMED.replace(FINISH, ""),
                    RESUMED.replace(DECISION, ""), f"{RESUMED}\n{FINISH}", f"{RESUMED}\n{DECISION}",
                    RESUMED.replace(FINISH, f"> Task :other:compileKotlin\n{FINISH}")):
            with self.subTest(log=log), self.assertRaisesRegex(Difference, TASK):
                self.check(["ic/app/src/main/kotlin/Main.kt"], fresh_log=log)

    def test_resumed_groups_cannot_change_outcome_or_borrow_other_compilation_evidence(self):
        for status in ("UP-TO-DATE", "FAILED", "FROM-CACHE", "unknown"):
            log = RESUMED.replace(HEADER, f"{HEADER} {status}", 1)
            with self.subTest(status=status), self.assertRaisesRegex(Difference, TASK):
                self.check(["ic/app/src/main/kotlin/Main.kt"], fresh_log=log)
        marker = f"Compilation log for task '{TASK}':"
        for other in ("", marker + "\n" + marker, marker.replace(":fresh:", ":ic:")):
            for log in (HEADER, RESUMED):
                with self.subTest(marker=other, log=log), self.assertRaisesRegex(Difference, TASK):
                    self.check(["ic/app/src/main/kotlin/Main.kt"], fresh_log=log, fresh_marker=other)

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
