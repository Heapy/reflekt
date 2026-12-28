"""Faults spanning several otherwise successful generated jobs."""
from pathlib import Path
import json
import tempfile
import unittest

from generated_matrix import artifact_names, check_fuzz, check_inventory, history_paths
from optimization_matrix import variants


class GeneratedMatrixTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.version = "2.5.0"
        self.seed = 2026362

    def test_partial_or_mixed_runs(self):
        expected = artifact_names("000731")
        self.assertEqual(len(expected), 10)
        self.assertIn("seed-000731-2.4.21-3", expected)
        for name in expected:
            (self.root / name).mkdir()
        check_inventory(self.root, "000731")
        shard = self.root / "seed-000731-2.5.0-0"
        shard.rmdir()
        with self.assertRaisesRegex(ValueError, "missing"):
            check_inventory(self.root, "000731")
        (self.root / "seed-731-2.5.0-0").mkdir()
        with self.assertRaisesRegex(ValueError, "unexpected"):
            check_inventory(self.root, "000731")

    def test_repeated_slice_including_its_own_success_log(self):
        batches = [[i, i + 32] for i in range(0, 512, 32)]
        commit = "b7" * 20
        other = "c9" * 20
        plan = dict(kotlin=self.version, seed=self.seed, modes=list(variants()), count=512, batches=batches,
                    revision=commit)
        # First Linux shard of 52241884539 plus the L9 Lite case and its Full control in all eight modes.
        rows = [f"Revision {commit}"]
        rows.extend(f"Kotlin {self.version}, seed {self.seed}, programs {a}..{b-1}" for a, b in batches)
        rows.append("Matched 39280 observations from 512 programs in 8 modes")

        def verify(shard=0, lines=rows, **change):
            (self.root / "batches.json").write_text(json.dumps({**plan, **change}))
            (self.root / "seed.log").write_text("\n".join(lines))
            return check_fuzz(self.root, self.version, self.seed, shard, commit)

        self.assertEqual(39280, verify())
        stale = [f"Revision {other}", *rows[1:]]
        for change in (dict(revision=other), dict(lines=stale), dict(lines=stale, revision=other),
                       dict(shard=1), dict(seed=731), dict(kotlin="2.4.21"), dict(count=511),
                       dict(modes=plan["modes"][:-1]), dict(batches=batches[:-1] + batches[:1]),
                       dict(lines=rows[1:]), dict(lines=rows[:1] + rows[2:]),
                       dict(lines=rows[:-1] + [rows[-1].replace("39280", "39264")]),
                       dict(lines=rows[:-1] + [rows[-1].replace("39280", "39279")])):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, "shard"):
                verify(**change)
        plan.pop("revision")
        with self.assertRaisesRegex(ValueError, "shard"):
            verify(lines=rows[1:])

    def test_context_for_history_and_reducer_cannot_be_swapped(self):
        label = f"stateful-{self.version}-{self.seed}-"
        history, proof = [self.root / (label + s) for s in ("first", "second")]
        (history / "history").mkdir(parents=True)
        (proof / "history").mkdir(parents=True)
        (proof / "replay").mkdir()
        lines = [f"Evidence: /repo/build/{p.name}" for p in (history, proof)]
        actual = history_paths(self.root, self.version, self.seed, lines)
        self.assertEqual(actual, (Path("/repo/build") / history.name, Path("/repo/build") / proof.name))
        for bad in (lines[1:], lines[::-1], lines + lines, lines[:1] * 2,
                    [line.replace("2.5.0", "2.4.21") for line in lines]):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "history"):
                history_paths(self.root, self.version, self.seed, bad)
