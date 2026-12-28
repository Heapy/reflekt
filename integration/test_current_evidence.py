"""An aborted local verification must not carry a previous run's verdict."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import failure_injection
import type_relations
import verify_bytecode


class CurrentEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.version = "2.5.0"

    def archived(self, directory, *files):
        paths = []
        for name in files:
            path = self.root / "build" / directory / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("old")
            paths.append(path)
        return paths

    def test_missing_fixture_invalidates_all_failure_policies(self):
        stale = self.archived("failures-2.5.0", "outcomes.json", "STRICT/normal.txt",
                              "HYBRID/normal.jar", "REPORT-safe.log")
        with patch.object(failure_injection, "ROOT", self.root), \
                patch.object(failure_injection, "FIXTURE", self.root / "absent"), \
                self.assertRaises(FileNotFoundError):
            failure_injection.verify(self.version)
        self.assertEqual([], [p.name for p in stale if p.exists()])

    def test_verifier_setup_failure_preserves_replay_but_invalidates_new_run(self):
        stale = self.archived("bytecode-2.5.0", "summary.json", "summary.md", "strict.ir", "hot/report/data.json")
        with patch.object(verify_bytecode, "ROOT", self.root), \
                patch.object(verify_bytecode, "prepare_verifier", side_effect=RuntimeError("setup")):
            with self.assertRaisesRegex(RuntimeError, "setup"):
                verify_bytecode.verify(self.version, "standard", replay=stale[0].parent)
            self.assertTrue(all(p.read_text() == "old" for p in stale))
            with self.assertRaisesRegex(RuntimeError, "setup"):
                verify_bytecode.verify(self.version)
        self.assertEqual([], [p.name for p in stale if p.exists()])

    def test_missing_classpath_invalidates_only_requested_type_matrix(self):
        stale = self.archived("type-relations/2.5.0", "lowered.txt", "fallback-partial.txt", "core-foreign.log")
        other, = self.archived("type-relations/2.4.21", "lowered.txt")
        args = ["type_relations.py", "--inputs", str(self.root / "missing.json"), "--kotlin", self.version]
        with patch.object(type_relations, "OUT", self.root / "build/type-relations"), \
                patch("sys.argv", args), self.assertRaises(FileNotFoundError):
            type_relations.main()
        self.assertEqual("old", other.read_text())
        self.assertEqual([], [p.name for p in stale if p.exists()])
