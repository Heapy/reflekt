import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from benchmark_inputs import MODULES, consumer, published_inputs, verify_inputs
from export_benchmarks import snapshot


class WorkloadTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)

    def test_removed_sources_and_build_outputs_do_not_survive(self):
        source = self.root / "integration"
        (source / "build").mkdir(parents=True)
        (source / "build/Leftover.kt").touch()
        (source / "Gone.kt").touch()
        with consumer("fixture-", self.root) as first:
            self.assertTrue((first / "Gone.kt").exists())
            self.assertFalse((first / "build").exists())
            (first / "Extra.kt").touch()
        (source / "Gone.kt").unlink()
        with consumer("fixture-", self.root) as second:
            self.assertEqual([], list(second.rglob("*.kt")))

    def test_snapshot_uses_the_published_binary_instead_of_sources_or_old_builds(self):
        (self.root / "gradle.properties").write_text("version=1-SNAPSHOT\n")
        for module in MODULES:
            name = "reflekt-" + module
            folder = self.root / "build/repo/io/heapy/reflekt" / name / "1-SNAPSHOT"
            folder.mkdir(parents=True)
            (folder / f"{name}-1-old.jar").write_bytes(b"old")
            (folder / f"{name}-1-new.jar").write_bytes(b"current")
            (folder / "maven-metadata.xml").write_text("""
                <metadata><versioning><snapshotVersions>
                  <snapshotVersion><extension>jar</extension><value>1-new</value>
                    <classifier>sources</classifier></snapshotVersion>
                  <snapshotVersion><extension>jar</extension><value>1-new</value></snapshotVersion>
                </snapshotVersions></versioning></metadata>""")
        start = {"revision": "head", "dirty": False, "published": published_inputs(self.root)}
        self.assertTrue(all(entry["bytes"] == 7 for entry in start["published"].values()))
        (folder / f"{name}-1-new.jar").write_bytes(b"altered")
        with patch("benchmark_inputs.inputs", return_value={**start, "published": published_inputs(self.root)}):
            with self.assertRaisesRegex(RuntimeError, "changed"):
                verify_inputs(start)

    def test_dirty_measurements_cannot_be_published(self):
        (self.root / "measurements.json").write_text(json.dumps({"dirty": True}))
        with self.assertRaisesRegex(ValueError, "dirty checkout"):
            snapshot(self.root, "scale", {})


if __name__ == "__main__":
    unittest.main()
