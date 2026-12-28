import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compiler_campaign import inputs
from compiler_mutation.evidence import save
from compiler_mutation.plan import VERSIONS, file_hash
from compiler_shards import freeze, restore


class ShardControlTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.control = self.root / "control"
        self.jar = self.root / "plugin.jar"
        self.jar.write_bytes(b"producer")
        self.paths = {}
        for v in VERSIONS:
            def files(*names):
                result = []
                for name in names:
                    file = self.root / (name + ".jar")
                    file.write_text(name)
                    result.append(str(file))
                return os.pathsep.join(result)

            self.paths[v] = dict(
                compiler=files(f"kotlin-compiler-embeddable-{v}"),
                full=files(f"kotlin-stdlib-{v}", f"kotlin-reflect-{v}"),
                runtime=files(f"kotlin-stdlib-{v}", "reflekt-runtime-1", "reflekt-core-1"),
                dsl=files("reflekt-dsl-1"),
            )
        hashes = {v: {name: [file_hash(Path(p)) for p in cp.split(os.pathsep)] for name, cp in row.items()}
                  for v, row in self.paths.items()}
        self.plan = dict(selected=["a", "b"], population="pilot", compiler=file_hash(self.jar), classpath=hashes)

    def publish(self):
        return freeze(self.control, self.plan, self.jar, self.paths, 2)

    def test_isolated_worker_recreates_classpaths_after_relocation(self):
        identifier = self.publish()
        moved = self.root / "other worker"
        self.control.rename(moved)
        self.assertNotIn(str(self.root), (moved / "manifest.json").read_text())
        self.assertEqual(len(list(moved.rglob("kotlin-stdlib-*.jar"))), 2)
        plan, shards, jar, paths = restore(moved, identifier)
        self.assertEqual((plan, shards), (self.plan, 2))
        self.assertEqual(jar.read_bytes(), self.jar.read_bytes())
        local = self.root / "inputs.json"
        save(local, paths)
        data, _ = inputs(local)
        for version, row in data.items():
            for kind, cp in row.items():
                files = [Path(p) for p in cp.split(os.pathsep)]
                self.assertTrue(all(moved in p.parents for p in files))
                self.assertEqual([file_hash(p) for p in files], plan["classpath"][version][kind])

    def test_rejects_wrong_dispatch_id_and_changed_shard_count(self):
        identifier = self.publish()
        with self.assertRaises(ValueError):
            restore(self.control, "wrong")
        manifest = self.control / "manifest.json"
        save(manifest, dict(json.loads(manifest.read_text()), shards=1))
        with self.assertRaises(ValueError):
            restore(self.control, identifier)

    def test_rejects_plan_and_artifact_edits(self):
        identifier = self.publish()
        for filename in ("plan.json", "compiler.jar", "reflekt-core-1.jar"):
            with self.subTest(filename=filename):
                file, = self.control.rglob(filename)
                original = file.read_bytes()
                if filename == "plan.json":
                    save(file, dict(self.plan, selected=["a"]))
                else:
                    file.write_bytes(original + b"-different")
                with self.assertRaises(ValueError):
                    restore(self.control, identifier)
                file.write_bytes(original)

    def test_invalid_partition_or_existing_directory_fails_before_replacement(self):
        for count in (0, 3):
            with self.assertRaises(ValueError):
                freeze(self.control, self.plan, self.jar, self.paths, count)
        self.assertFalse(self.control.exists())
        identifier = self.publish()
        with self.assertRaises(FileExistsError):
            self.publish()
        self.assertEqual(restore(self.control, identifier)[0], self.plan)


if __name__ == "__main__":
    unittest.main()
