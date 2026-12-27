import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

import replay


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
