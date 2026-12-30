from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import subprocess
import sys

from compiler_profile_inputs import PROFILES
from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, file_hash
from compiler_mutation.runner import artifact
from compiler_profile_shards import aggregate, replay_jobs
from test_compiler_profile_reports import selector_log


class ProfileShardTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.table = [
            dict(id="x", slot=0, shard=1, planned=["selectors"]),
            dict(id="y", slot=1, shard=0, planned=["selectors"]),
            dict(id="z", slot=2, shard=None, planned=[]),
        ]
        self.control = PROFILES["selectors"][-1]
        entry = dict(values={"application": self.control, "REPORT.calls": 9}, caller=None, hits={"Selectors": []}, status="ok")
        self.before = {"selectors": {v: (entry, {"Selectors": [0, 1]}) for v in VERSIONS}}

    def emit(self, role, row, name, version, path):
        path.mkdir(parents=True)
        changed = row["id"] == "x"
        hit = role == "marked"
        values = self.control.replace("left", "second") if changed else self.control
        save(path / "processes.json", [["Selectors", 0], ["application", 0]])
        (path / "Selectors.log").write_text(selector_log() + (f"Reflekt mutation site {row['slot']}\n" if hit else ""))
        (path / "application.log").write_text(values + "\n")
        (path / "classes/boundary").mkdir(parents=True)
        (path / "classes/boundary/SelectorsKt.class").write_bytes(values.encode())
        save(path / "receipt.json", dict(
            status="ok", values={"application": values, "REPORT.calls": 9}, caller=None, artifact=artifact(path / "classes"),
            hits={"Selectors": [row["slot"]] if hit else []},
            logs={p.name: file_hash(p) for p in path.glob("*.log")},
        ))

    def replay(self, invoke=None):
        return replay_jobs(self.root, self.table, self.before, self.root / "controls", invoke)

    def test_current_cli_exposes_a_separate_gate(self):
        for tool in ("compiler_profile_shards.py", "compiler_shards.py", "compiler_campaign.py"):
            launcher = Path(__file__).with_name(tool)
            args = [] if tool == "compiler_campaign.py" else ["--bundle", "input", "merge"]
            help_text = subprocess.check_output([sys.executable, "-B", launcher, *args, "--help"], text=True)
            self.assertIn("40%", help_text)
            self.assertIn("85%", help_text)
            self.assertIn("target", help_text)

    def test_only_shared_response_repeats_are_permitted(self):
        results = self.replay(self.emit)
        self.assertEqual(self.replay(), results)
        self.assertEqual(results["x"]["selectors"]["status"], "value_change")
        self.assertEqual(results["y"]["selectors"]["status"], "survived")
        self.assertNotIn("z", results)
        stray = self.root / "y/selectors" / VERSIONS[-1] / "plain"
        stray.mkdir()
        with self.assertRaises(ValueError):
            self.replay()
        stray.rmdir()
        phase = self.root / "x/selectors" / VERSIONS[0] / "plain"
        phase.rename(phase.with_name("lost"))
        with self.assertRaises(ValueError):
            self.replay()

    def test_hybrid_short_circuit_requires_public_proof_and_rejects_lost_trials(self):
        row = dict(self.table[0], shard=0, planned=["selectors", "enums"], paired=["selectors", "enums"])
        results = replay_jobs(self.root, [row], self.before, self.root / "controls", self.emit, hybrid=True)
        self.assertEqual(list(results["x"]), ["selectors"])
        self.assertEqual(aggregate([row], [results], hybrid=True), results)
        with self.assertRaises(ValueError):
            aggregate([row], [results])
        incomplete = {"x": {"selectors": {"status": "survived"}}}
        with self.assertRaises(ValueError):
            aggregate([row], [incomplete], hybrid=True)
        with self.assertRaises(ValueError):
            replay_jobs(self.root, [row], self.before, self.root / "controls")

    def test_merge_never_accepts_forged_ids_overlaps_missing_trials_or_wrong_profile(self):
        results = self.replay(self.emit)
        parts = [{"y": results["y"]}, {"x": results["x"]}]
        merged = aggregate(self.table, parts)
        self.assertEqual(list(merged), ["x", "y", "z"])
        self.assertEqual(merged["z"], {})
        for wrong in (parts[:1], parts + [parts[0]], parts[::-1], [parts[0], {}],
                      [parts[0], {"x": {"other": {}}}], [parts[0], {"x": {}, "z": {}}],
                      [parts[0], {"x": {"selectors": {"status": "killed"}}}]):
            with self.subTest(wrong=wrong), self.assertRaises(ValueError):
                aggregate(self.table, wrong)


if __name__ == "__main__":
    unittest.main()
