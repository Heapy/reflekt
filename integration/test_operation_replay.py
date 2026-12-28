"""A replay must match the stage, source map, diagnostic and both observed transcripts."""
from contextlib import redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

import operation_coverage as coverage
from operation_evidence import ProbeFailure
from operation_examples import test_id
from test_operation_coverage import CONTEXT, REGISTRY


class OperationReplayTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = root = Path(temp.name)
        (root / "integration").mkdir()
        for name in ("settings.gradle.kts", "gradle.properties"):
            shutil.copyfile(coverage.ROOT / "integration" / name, root / "integration" / name)
        table = root / "compiler/build/capabilities/operations.html"
        table.parent.mkdir(parents=True)
        table.touch()
        self.enterContext(redirect_stderr(io.StringIO()))
        self.enterContext(redirect_stdout(io.StringIO()))
        self.enterContext(patch.object(coverage, "ROOT", root))
        self.enterContext(patch.object(coverage, "inventory", return_value=REGISTRY))
        self.enterContext(patch.object(coverage, "check_table"))
        self.publish = Mock()
        original = subprocess.run

        def invoke(command, **kwargs):
            if command[0] == "./gradlew":
                return self.publish(command, **kwargs)
            return original(command, **kwargs)

        self.enterContext(patch.object(subprocess, "run", invoke))
        self.verify = self.enterContext(patch.object(coverage, "verify", side_effect=self.probe))
        self.axis = "positive"
        self.reference, self.actual = "value", "wrong"
        self.diagnostic = "example mismatch"
        self.listing = "first bytecode"
        with patch.object(sys, "argv", ["operation_coverage.py", "--kotlin", "2.5.0"]), self.assertRaises(ProbeFailure):
            coverage.main()
        self.path, = (root / "build/operation-failures").glob("*/manifest.json")
        self.verify.reset_mock()

    def probe(self, project, kotlin, files, registry, rows, dependencies, history):
        history.append(coverage.stage("baseline", 11))
        (project / "src/common/Edit.kt").write_text("package specimen\nconst val EPOCH = 11\n")
        (project / "baseline-kotlin.txt").write_text(self.actual)
        (project / "baseline-kotlin.bytecode").write_text(self.listing)
        (project / "baseline-kotlinOriginal.txt").write_text(self.reference)
        (project / "baseline.log").write_text(f"i: file:///KotlinOperations.kt:2:9 Reflekt REPORT: {self.diagnostic}\n")
        raise ProbeFailure(test_id(CONTEXT), self.axis, "same error description")

    def replay(self):
        with patch.object(sys, "argv", ["operation_coverage.py", "--replay", str(self.path)]), \
                self.assertRaises(SystemExit) as result:
            coverage.main()
        return result.exception.code

    def test_identical_discrepancy_and_four_distinct_witnesses(self):
        self.assertEqual(1, self.replay())
        for field in ("reference", "actual", "diagnostic", "axis"):
            with self.subTest(field=field), patch.object(self, field, "negative"):
                self.assertEqual(2, self.replay())

        def later(project, kotlin, files, registry, rows, dependencies, history):
            try:
                self.probe(project, kotlin, files, registry, rows, dependencies, history)
            finally:
                history.append(coverage.stage("incremental", 23))

        self.verify.side_effect = later
        self.assertEqual(2, self.replay())
        self.verify.side_effect = None
        self.assertEqual(3, self.replay())

        def clean(project, kotlin, files, registry, rows, dependencies, history):
            for tag in (*coverage.STAGES, "strict"):
                history.append(coverage.stage(tag, 11 if tag == "baseline" else 23))
            (project / "baseline-kotlinOriginal.txt").write_text(self.reference)
            (project / "baseline-kotlin.txt").write_text(self.reference)

        self.verify.side_effect = clean
        self.assertEqual(0, self.replay())
        self.reference = "new reference"
        self.assertEqual(3, self.replay())

    def test_execution_failure_is_not_a_counterexample(self):
        for action in (self.publish, self.verify):
            with self.subTest(action=action), patch.object(action, "side_effect",
                                                           subprocess.CalledProcessError(1, ["gradle"])):
                self.assertEqual(3, self.replay())

    def test_shifted_source_map_and_incompatible_history_or_toolchain_stop_before_verification(self):
        generate = coverage.generate

        def shifted(*args):
            source, locations = generate(*args)
            return "\n" + source, {i + 1: key for i, key in locations.items()}

        def shifted_map(*args):
            source, locations = shifted(*args)
            return source[1:], locations

        for incompatible in (shifted, shifted_map):
            with patch.object(coverage, "generate", incompatible):
                self.assertEqual(3, self.replay())
        original = self.path.read_text()
        for field in ("passes", "edits", "toolchain"):
            data = json.loads(original)
            data[field] = [] if field != "toolchain" else {"java": "obsolete"}
            self.path.write_text(json.dumps(data))
            with self.subTest(field=field):
                self.assertEqual(3, self.replay())
        self.verify.assert_not_called()

    def test_strict_requires_a_real_compilation_failure_for_each_rejected_module(self):
        project = self.root / "build/operations-2.5.0"
        text = """> Task :kotlin:compileKotlin FAILED
e: file:///project/src/kotlin/KotlinOperations.kt:2:4 Reflekt STRICT: unsupported (reason)
* What went wrong:
Execution failed for task ':kotlin:compileKotlin' (registered by plugin 'org.jetbrains.kotlin.jvm').
> A failure occurred while executing org.jetbrains.kotlin.compilerRunner.btapi.BuildToolsApiCompilationWork
   > Kotlin compiler error
"""

        def trial(code, log):
            def run(command, stdout, **kwargs):
                stdout.write(log)
                return subprocess.CompletedProcess(command, code)

            with patch.object(subprocess, "run", run):
                return coverage.gradle(project, "2.5.0", "strict", 23, strict=True)

        self.assertEqual(text, trial(1, text))
        accepted = "".join(f"> Task :{module}:compileKotlin\n" for module in ("dsl", "lite", "kotlin"))
        accepted += "BUILD SUCCESSFUL in 7s\n"
        with self.assertRaises(ProbeFailure):
            trial(0, accepted)
        for log in ("", accepted.replace(":dsl:compileKotlin", ":dsl:compileKotlin UP-TO-DATE"), text):
            with self.subTest(log=log), self.assertRaises(RuntimeError):
                trial(0, log)
        for code, log in ((137, text), (1, "failed to download"), (1, text.replace("compiler error", "daemon error")),
                          (1, text + "> Task :dsl:compileKotlin FAILED\n"), (1, text.replace("/kotlin/", "/lite/"))):
            with self.subTest(code=code, log=log), self.assertRaises(RuntimeError):
                trial(code, log)

    def test_same_operation_and_message_with_a_different_bytecode_failure(self):
        for axis in ("bytecode", "incremental"):
            with self.subTest(axis=axis):
                self.axis = axis
                existing = set((self.root / "build/operation-failures").glob("*/manifest.json"))
                with self.assertRaises(ProbeFailure):
                    coverage.run("2.5.0")
                self.path, = set((self.root / "build/operation-failures").glob("*/manifest.json")) - existing
                self.assertEqual(1, self.replay())
                with patch.object(self, "listing", "different bytecode"):
                    self.assertEqual(2, self.replay())
