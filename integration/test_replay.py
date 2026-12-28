from contextlib import redirect_stderr, redirect_stdout
from dataclasses import asdict, replace
from enum import IntEnum
import io
import json
from pathlib import Path
from runpy import run_path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from fuzz import runner
from fuzz.build import BuildError
from fuzz.observations import Difference
import replay
from stateful.builds import FIXTURE


class ReplayTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        sources = self.root / "source/module"
        sources.mkdir(parents=True)
        (sources / "Example.kt").write_text("val π = 3.14\n", encoding="utf-8")
        first = self.root / "a.jar"
        first.write_bytes(b"first")
        second = self.root / "b.jar"
        second.write_bytes(b"second")
        self.request = dict(fixture=sources.parent, seed=2**59 + 1, kotlin="2.4.21",
                            passes=["SHARED_REFERENCES"], classpath=[second, first, sources],
                            edits=[{"add": "π"}, {"delete": "π"}], expected="one\r\ntwo\n",
                            actual="one\ntwo\n", command=["python3", "integration/fuzz.py", "--replay", "{manifest}"])
        self.bundle = self.root / "failed sample"

    def test_move_after_build_directory_is_gone(self):
        manifest = replay.record(self.bundle, **self.request)
        self.assertEqual(self.bundle / "manifest.json", manifest)
        shutil.rmtree(self.request["fixture"])
        destination = self.bundle.rename(self.root / "copied case")
        file = destination / manifest.name
        result = json.loads(file.read_text(encoding="utf-8"))
        self.assertEqual(result["seed"], self.request["seed"])
        self.assertEqual(result["kotlin"], "2.4.21")
        self.assertEqual(result["edits"], self.request["edits"])
        self.assertEqual(result["passes"], self.request["passes"])
        self.assertEqual([e["name"] for e in result["classpath"]], ["b.jar", "a.jar", "module"])
        self.assertNotEqual(result["classpath"][0]["sha256"], result["classpath"][1]["sha256"])
        self.assertRegex(result["revision"], r"^[0-9a-f]{40,64}$")
        self.assertIn("version", result["toolchain"]["java"])
        self.assertEqual((destination / "expected.txt").read_bytes(), self.request["expected"].encode())
        self.assertEqual((destination / "actual.txt").read_bytes(), self.request["actual"].encode())
        self.assertEqual(replay.arguments(file), [sys.executable, "integration/fuzz.py", "--replay", str(file.resolve())])

    def test_stale_output_or_source_does_not_replay_silently(self):
        for relative in ("fixture/module/Example.kt", "expected.txt", "actual.txt"):
            with self.subTest(relative=relative):
                out = self.bundle / relative.replace("/", "_")
                manifest = replay.record(out, **self.request)
                (out / relative).write_bytes(b"changed")
                with self.assertRaisesRegex(ValueError, "changed"):
                    replay.arguments(manifest)

    def test_rejects_mixed_runs_and_incompatible_schema(self):
        manifest = replay.record(self.bundle, **self.request)
        with self.assertRaises(FileExistsError):
            replay.record(self.bundle, **self.request)
        data = json.loads(manifest.read_text())
        for key, value in [("schema", 999), ("command", ["python3", "unknown.py", "--replay", "{manifest}"])]:
            manifest.write_text(json.dumps({**data, key: value}))
            with self.assertRaises(ValueError):
                replay.arguments(manifest)


class DriverTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        (self.root / "build").mkdir()
        self.sources = self.root / "inputs"
        self.sources.mkdir()
        (self.sources / "Full1.kt").write_text('observe("p1", "value")')
        self.jar = self.root / "reflekt-runtime-1.jar"
        self.jar.write_bytes(b"recorded")
        self.target = Difference("p1", "value", "observe\tp1\tvalue\t12\t\t\t", "observe\tp1\tvalue\t13\t\t\t")
        self.events = []
        self.stderr = io.StringIO()
        self.enterContext(redirect_stderr(self.stderr))
        self.enterContext(redirect_stdout(io.StringIO()))
        self.enterContext(patch.object(runner, "ROOT", self.root))
        original = subprocess.run

        def invoke(command, **kwargs):
            if command[0] == "./gradlew":
                self.assertIn("publishAllPublicationsToFixtureRepository", command)
                self.assertTrue(kwargs["check"])
                self.events.append("publish")
                return subprocess.CompletedProcess(command, 0)
            return original(command, **kwargs)

        self.enterContext(patch.object(subprocess, "run", invoke))

    def manifest(self, *, stateful=False):
        if stateful:
            command = ["python3", "integration/stateful.py", "--replay", "{manifest}"]
            edits = [{"op": "model", "value": 13}]
            expected, actual = "1\n", "2\n"
        else:
            command = runner.COMMAND
            edits = [{"kind": "comparison", "surface": "full", "mode": "enabled",
                      "target": asdict(self.target), "programs": [1]}]
            expected, actual = self.target.expected + "\n", self.target.actual + "\n"
        return replay.record(self.root / "record", fixture=FIXTURE if stateful else self.sources, seed=3,
                             check="route providers" if stateful else None, kotlin="2.4.21",
                             layout={name: replay.digest(self.jar) for name in ("000-initial", "001-model")}
                             if stateful else None,
                             passes=runner.variants()["enabled"], classpath=[self.jar],
                             edits=edits, expected=expected, actual=actual, command=command)

    def test_publishes_then_compares_the_recorded_target_on_the_original_compiler(self):
        path = self.manifest()
        self.jar.write_bytes(b"rebuilt at same git revision")
        different = replace(self.target, actual=self.target.actual.replace("13", "14"))
        scenarios = [([], [], 0), ([self.target], [self.target], 1), ([self.target], [], 1),
                     ([different], [], 2), ([], [self.target], 2), ([self.target], [different], 2),
                     (BuildError("failed compilation"), [], 3), ([self.target], RuntimeError("JVM crashed"), 3),
                     (subprocess.TimeoutExpired("java", 5), [self.target], 3)]
        for primary, other, code in scenarios:
            with self.subTest(primary=primary, other=other):
                self.events.clear()

                def evaluate(_, compiler, modes, surfaces):
                    self.events.append(compiler)
                    mismatches = primary if compiler == "2.4.21" else other
                    if isinstance(mismatches, Exception):
                        raise mismatches
                    row = mismatches[0].actual if mismatches else self.target.expected
                    yield runner.Result(surfaces[0], modes[0], self.target.expected + "\n",
                                        row + "\n", mismatches, [self.jar])

                with patch.object(runner, "evaluate", evaluate):
                    self.assertEqual(code, runner.replay(path))
                self.assertEqual(["publish", "2.4.21", "2.5.0"], self.events)
        self.assertIn("SHA-256", self.stderr.getvalue())
        self.assertIn(self.jar.name, self.stderr.getvalue())

    def test_a_changed_reference_or_tampered_target_cannot_establish_a_fix(self):
        path = self.manifest()
        result = runner.Result("full", "enabled", "different", "different", [], [self.jar])
        with patch.object(runner, "evaluate", return_value=[result]):
            self.assertEqual(3, runner.replay(path))
        data = json.loads(path.read_text())
        data["edits"][0]["target"]["actual"] = "unrelated"
        path.write_text(json.dumps(data))
        self.events.clear()
        with patch.object(runner, "evaluate") as evaluate:
            self.assertEqual(3, runner.replay(path))
            evaluate.assert_not_called()
        self.assertFalse(self.events)

    def test_missing_or_repeated_results_and_a_failed_publication_are_inconclusive(self):
        path = self.manifest()
        clean = runner.Result("full", "enabled", self.target.expected + "\n", self.target.expected + "\n", [], [self.jar])
        for results in ([], [clean, clean], [replace(clean, surface="lite")], [replace(clean, mode="disabled")]):
            with patch.object(runner, "evaluate", return_value=results):
                self.assertEqual(3, runner.replay(path))
        with patch.object(runner, "evaluate") as evaluate, \
                patch.object(runner, "publish", side_effect=subprocess.CalledProcessError(1, ["./gradlew"])):
            self.assertEqual(3, runner.replay(path))
            evaluate.assert_not_called()

    def test_revision_and_toolchain_changes_are_not_silent_and_do_not_block_replay(self):
        path = self.manifest()
        data = json.loads(path.read_text())
        data["revision"] = "0" * 40
        data["toolchain"]["java"] = "old JDK"
        path.write_text(json.dumps(data))
        clean = runner.Result("full", "enabled", self.target.expected + "\n", self.target.expected + "\n", [], [self.jar])
        with patch.object(runner, "evaluate", return_value=[clean]):
            self.assertEqual(0, runner.replay(path))
        for text in ("revision", "toolchain", "old JDK"):
            self.assertIn(text, self.stderr.getvalue())
        self.assertNotIn("SHA-256", self.stderr.getvalue())

    def test_stateful_republishes_before_project_creation_and_checks_the_same_edit(self):
        path = self.manifest(stateful=True)
        data = json.loads(path.read_text())
        main = run_path(str(replay.ROOT / "integration/stateful.py"))["main"]
        driver = main.__globals__
        for check, edits, code in (("route providers", data["edits"], 1), ("providers", data["edits"], 2),
                                   ("route providers", [], 2), ("build status", data["edits"], 3)):
            self.events.clear()

            def run(*args, **kwargs):
                self.events.append("run")
                return driver["Failure"](edits, driver["Difference"](check, 1, 2), self.root, [self.jar])

            with patch.dict(driver, ROOT=self.root, kotlin_toolchain=lambda *_: None, run=run), \
                    patch.object(sys, "argv", ["stateful.py", "--replay", str(path)]), \
                    self.assertRaises(SystemExit) as caught:
                main()
            self.assertEqual(code, caught.exception.code)
            self.assertEqual(["publish", "run"], self.events)

    def test_a_driver_crash_or_an_untyped_process_exit_cannot_certify_reproduction(self):
        path = self.manifest()
        for error in (ImportError("missing driver dependency"), subprocess.CalledProcessError(1, ["gradle"]),
                      SystemExit(1)):
            with self.subTest(error=error), patch.object(replay, "run_path", side_effect=error):
                self.assertEqual(3, replay.guarded(replay.dispatch, path))
        class Other(IntEnum):
            FAILURE = 1

        for result in (1, Other.FAILURE):
            with patch.object(replay, "run_path", return_value={"replay": lambda _: result}):
                self.assertEqual(3, replay.guarded(replay.dispatch, path))

    def test_stateful_failure_requires_matching_toolchain_and_unmodified_current_fixture(self):
        path = self.manifest(stateful=True)
        driver = run_path(str(replay.ROOT / "integration/stateful.py"))["replay_history"]
        original = json.loads(path.read_text())
        for field in ("java", "gradle", "python"):
            data = json.loads(json.dumps(original))
            data["toolchain"][field] = "different"
            path.write_text(json.dumps(data))
            with self.subTest(field=field):
                self.assertEqual(3, replay.guarded(driver, path))
                self.assertIn(field, self.stderr.getvalue())
        path.write_text(json.dumps(original))
        with patch.dict(driver.__globals__, FIXTURE=self.sources):
            self.assertEqual(3, replay.guarded(driver, path))
        self.assertFalse(self.events)

    def test_compiler_failure_witness_distinguishes_errors_at_the_same_step(self):
        driver = run_path(str(replay.ROOT / "integration/stateful.py"))["replay_history"]
        mod = driver.__globals__
        edits = [{"op": "model", "value": 2147483648}]
        task = ":ic:app:compileKotlin"
        text = "e: app/src/main/kotlin/Model.kt:3:24 Initializer type mismatch"
        cause = dict(status=1, failures={task: "Kotlin compiler: INITIALIZER_TYPE_MISMATCH"},
                     diagnostics={"ic": [text], "fresh": []})
        diff = mod["Difference"]("build status", 0, cause)
        path = replay.record(self.root / "record", fixture=FIXTURE, seed=3, kotlin="2.5.0",
                             passes=[], classpath=[], edits=edits, check=diff.check,
                             layout={name: replay.digest(self.jar) for name in ("000-initial", "001-model")},
                             expected=diff.expected, actual=diff.actual,
                             command=["python3", "integration/stateful.py", "--replay", "{manifest}"])
        for messages, failure_edits, code in (([text], edits, 1), ([text, "extra"], edits, 2),
                                              (["other"], edits, 2), ([text], [], 2)):
            actual = {**cause, "diagnostics": {"ic": messages, "fresh": []}}
            result = mod["Failure"](failure_edits, mod["Difference"]("build status", 0, actual), self.root, [])
            with self.subTest(messages=messages, step=failure_edits), patch.dict(
                mod, ROOT=self.root, kotlin_toolchain=lambda *_: None, run=lambda *a, **k: result
            ):
                self.assertEqual(code, replay.guarded(driver, path))
        stale = path.parent / "actual.txt"
        stale.write_text("1\n")
        data = json.loads(path.read_text())
        data["sha256"]["actual.txt"] = replay.digest(stale)
        path.write_text(json.dumps(data))
        self.assertEqual(3, replay.guarded(driver, path))

    def test_stateful_identical_edit_needs_the_same_generated_sources(self):
        path = self.manifest(stateful=True)
        driver = run_path(str(replay.ROOT / "integration/stateful.py"))["replay_history"]
        original = self.jar.read_bytes()

        class Project:
            classpath = []

            def __init__(self, work, *args):
                self.work = work
                work.mkdir()

            def build(self, number, after, before, edit):
                folder = self.work / f"{number:03}-{edit['op']}"
                folder.mkdir()
                (folder / "sources.json").write_bytes(original if number != changed else b"shift")
                return folder

        for changed, expected in ((None, 0), (0, 3), (1, 3)):
            with self.subTest(step=changed), patch.dict(driver.__globals__, ROOT=self.root, Project=Project,
                                                      kotlin_toolchain=lambda *_: None, verify=lambda *_: []):
                self.assertEqual(expected, replay.guarded(driver, path))
        data = json.loads(path.read_text())
        del data["sha256"]["scenario"]
        path.write_text(json.dumps(data))
        self.events.clear()
        with patch.dict(driver.__globals__, workspace=lambda *_: self.fail("Started an unbound history")):
            self.assertEqual(3, replay.guarded(driver, path))
        self.assertFalse(self.events)
