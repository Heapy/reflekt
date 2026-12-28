"""A compiler rejection must remain distinguishable from a failed Gradle invocation."""
from pathlib import Path
import tempfile
import unittest

from .edits import State
from .oracle import Difference, verify


def rejection(folder, message="Unresolved reference", side="ic", kind="UNRESOLVED_REFERENCE"):
    source = (folder.parent / "project" / side / "app/src/main/kotlin/Model.kt").as_uri()
    task = f":{side}:app:compileKotlin"
    return f"""> Task {task} FAILED
e: {source}:3:24 {message}
* What went wrong:
Execution failed for task '{task}' (registered by plugin 'org.jetbrains.kotlin.jvm').
> A failure occurred while executing org.jetbrains.kotlin.compilerRunner.btapi.BuildToolsApiCompilationWork
   > Kotlin compiler: {kind}
       Kotlin compiler error
         {message}
* Try:
"""


def verify_status(folder, text, code=1):
    (folder / "exit.txt").write_text(f"{code}\n")
    (folder / "build.log").write_text(text)
    verify(folder, State(), None, None, {"op": "initial"}, None, "2.5.0")


class BuildStatusTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.step = Path(temp.name) / "history" / "001-model"
        self.step.mkdir(parents=True)

    def witness(self, text, folder=None):
        with self.assertRaises(Difference) as failed:
            verify_status(folder or self.step, text)
        self.assertEqual("build status", failed.exception.check)
        return failed.exception.witness

    def test_normalize_directories_but_preserve_failed_tasks_and_every_diagnostic(self):
        other = self.step.parents[1] / "other history" / "001-model"
        other.mkdir(parents=True)
        text = rejection(self.step)
        reference = self.witness(text)
        self.assertEqual(reference, self.witness(rejection(other), other))
        for changed in (rejection(self.step, side="fresh"), text + rejection(self.step, side="fresh"),
                        rejection(self.step, kind="INITIALIZER_TYPE_MISMATCH"), text.replace(":3:24", ":3:25"),
                        text.replace("Unresolved", "Ambiguous"), text +
                        next(line for line in text.splitlines() if line.startswith("e: ")) + " (additional)\n"):
            with self.subTest(changed=changed):
                self.assertNotEqual(reference, self.witness(changed))

    def test_transport_daemon_and_mixed_errors_are_not_compiler_disagreements(self):
        text = rejection(self.step)
        for exit_code, log in ((137, text), (1, "Could not resolve compiler"), (1, "daemon disappeared"),
                               (1, text + "> Task :fresh:api:jar FAILED\n"),
                               (1, text.replace("Kotlin compiler: UNRESOLVED_REFERENCE", "Could not resolve files")),
                               (1, text.replace("e: file:", "e: unusual file:")), (1, text + "* What went wrong:\n")):
            with self.subTest(code=exit_code, log=log), self.assertRaises(RuntimeError):
                verify_status(self.step, log, exit_code)

    def test_unexpected_acceptance_needs_an_executed_compiler(self):
        accepted = "> Task :ic:app:compileKotlin\n> Task :fresh:app:compileKotlin\nBUILD SUCCESSFUL in 2s\n"
        (self.step / "exit.txt").write_text("0\n")
        for log, kind in ((accepted, Difference), ("", RuntimeError), ("BUILD SUCCESSFUL in 1s", RuntimeError)):
            (self.step / "build.log").write_text(log)
            with self.subTest(log=log), self.assertRaises(kind):
                verify(self.step, State(broken=True), None, None, {"op": "broken"}, None, "2.5.0")
