"""Rehearse a real index transition without relying on the checkout's history depth."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from . import KOTLIN, ROOT, VERSION, migration


class TransitionTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "repo"
        self.root.mkdir()
        self.work = Path(temp.name) / "evidence"
        self.work.mkdir()
        self.git("init", "-q")
        self.source = self.root / migration.FORMAT
        self.source.parent.mkdir(parents=True)
        self.guide = self.root / "docs/migration.html"
        self.guide.parent.mkdir()
        self.patch = patch.object(migration, "ROOT", self.root)
        self.patch.start()
        self.addCleanup(self.patch.stop)

    def git(self, *args):
        return subprocess.check_output([
            "git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgSign=false", "-c", "core.hooksPath=/dev/null", *args,
        ], cwd=self.root, text=True).strip()

    def commit(self, title):
        self.git("add", ".")
        self.git("commit", "-qm", title)
        return self.git("rev-parse", "HEAD")

    def format(self, version):
        self.source.write_text(f"const val VERSION = {version}\n")
        self.guide.write_text(f"Format {version} changes\n")

    def test_selects_last_source_tree_before_transition_even_after_unrelated_edits(self):
        self.format(39)
        self.commit("First build of 39")
        (self.root / "fix.kt").write_text("class Fixed")
        previous = self.commit("Last build of 39")
        self.format(40)
        self.commit("Upgrade to 40")
        self.source.write_text(self.source.read_text() + "// later edit\n")
        self.commit("Document version")
        current, project = migration.previous(self.work)
        self.assertEqual(40, current)
        self.assertEqual("class Fixed", (project / "fix.kt").read_text())
        self.assertEqual({"revision": previous, "previous": 39, "current": 40},
                         json.loads((self.work / "migration.json").read_text()))

    def test_merge_uses_the_preceding_first_parent_build(self):
        self.format(39)
        self.commit("First build of 39")
        self.git("branch", "topic")
        (self.root / "fix.kt").write_text("class Fixed")
        previous = self.commit("Last build of 39")
        self.git("checkout", "-q", "topic")
        self.format(40)
        self.commit("New format on a feature branch")
        self.git("checkout", "-q", "-")
        self.git("merge", "-q", "--no-ff", "-m", "Land transition", "topic")
        migration.previous(self.work)
        self.assertEqual(previous, json.loads((self.work / "migration.json").read_text())["revision"])

    def test_uncommitted_transition_uses_head_and_requires_documentation(self):
        self.format(39)
        previous = self.commit("Last build of 39")
        self.source.write_text("const val VERSION = 40\n")
        with self.assertRaisesRegex(AssertionError, "Undocumented generated format"):
            migration.previous(self.work)
        self.guide.write_text("Format 40 changes\n")
        migration.previous(self.work)
        self.assertEqual(previous, json.loads((self.work / "migration.json").read_text())["revision"])

    def test_release_rejects_skipped_transition_before_either_publication(self):
        self.format(38)
        self.commit("Last build of 38")
        self.format(40)
        self.commit("Accidentally skip 39")
        tool = self.root / "integration"
        shutil.copytree(ROOT / "integration/release", tool / "release")
        shutil.copy2(ROOT / "integration/release.py", tool)
        (self.root / "gradle.properties").write_text(f"version={VERSION}\n")
        result = subprocess.run([sys.executable, "integration/release.py", "--kotlin", KOTLIN[0]],
                                cwd=self.root, env={**os.environ, "PYTHONPATH": str(ROOT / "integration")},
                                text=True, capture_output=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Expected format 39 before 40, found 38", result.stderr)
        self.assertFalse(any((self.root / "build").glob("release-*/*/publication.log")))
        [log] = (self.root / "build").glob("release-*/migration.log")
        self.assertIn("Expected format 39 before 40, found 38", log.read_text())

    def test_missing_history_never_skips_the_upgrade(self):
        self.format(40)
        self.commit("Only current snapshot")
        with self.assertRaisesRegex(AssertionError, "fetch-depth: 0"):
            migration.previous(self.work)
        self.assertFalse((self.work / "migration.json").exists())
