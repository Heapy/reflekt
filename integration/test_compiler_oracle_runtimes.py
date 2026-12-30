import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from compiler_mutation.plan import VERSIONS, file_hash
from compiler_oracle_runtimes import check_runtimes, observe, packed_command
from compiler_profile_inputs import PROFILES, module_paths


class OracleRuntimesTest(unittest.TestCase):
    def test_packing_preserves_classpath_order_and_keeps_each_provider_with_its_module(self):
        for profile in ("schema-update", "published-defaults"):
            with self.subTest(profile=profile), TemporaryDirectory() as work:
                root = Path(work)
                classes = root / "classes"
                modules = module_paths(profile, classes)
                for module in modules:
                    (module / "META-INF/services").mkdir(parents=True)
                    (module / "META-INF/services/Index").write_text(module.name)
                    (module / "Provider.class").write_bytes(module.name.encode())
                paths = ["caller", str(modules[1]), "library", str(modules[0]), "fallback"]
                command = ["java", "-Xverify:all", "-cp", os.pathsep.join(paths), "Main", "plugin"]
                packed = packed_command(command, profile, classes, root)
                self.assertEqual(packed[:3] + packed[4:], command[:3] + command[4:])
                self.assertEqual(command[3].split(os.pathsep), paths)
                updated = packed[3].split(os.pathsep)
                self.assertEqual(updated[::2], paths[::2])
                for path, module in zip(updated[1::2], reversed(modules), strict=True):
                    with ZipFile(path) as jar:
                        self.assertEqual(jar.read("META-INF/services/Index"), module.name.encode())
                        self.assertEqual(jar.read("Provider.class"), module.name.encode())

    def test_rejects_missing_duplicate_and_empty_output_before_launch(self):
        with TemporaryDirectory() as work:
            folder = Path(work)
            classes = folder / "classes"
            classes.mkdir()
            for parts in ([], [classes], [classes, classes]):
                with self.assertRaises(ValueError):
                    packed_command(["java", "-cp", os.pathsep.join(map(str, parts))], "slots", classes, folder)

    def test_replay_preserves_per_version_values_and_records_all_failures_before_exiting(self):
        with TemporaryDirectory() as work:
            root = Path(work)
            name = "route-order"
            counts = {v: {"enabled": 0, "disabled": 0} for v in VERSIONS}
            applications = {}
            for version in VERSIONS:
                value = PROFILES[name][-1].replace("7:true:true", version)
                for mode in ("oracle", "enabled", "disabled"):
                    classes = root / version / name / mode / "classes"
                    classes.mkdir(parents=True)
                    (classes / "Screen.class").write_bytes(b"fixture")
                    (classes.parent / "application.log").write_text(value + "\n")
                    # Exercise real subprocess capture with a value that changes only for the packaged application.
                    script = "import sys; print(sys.argv[1] + ('!' if sys.argv[-1].endswith('.jar') else ''))"
                    applications[version, mode] = (["java", "-c", script, value, "-cp", str(classes)], 10)
            java = Path(sys.executable)
            with self.assertRaisesRegex(ValueError, "Both K2s"):
                check_runtimes(root, name, {}, applications, [java])
            for commands, javas in [({}, [java]), (applications, []), (applications, [java, java])]:
                with self.assertRaisesRegex(ValueError, "distinct"):
                    check_runtimes(root, name, counts, commands, javas)
            with self.assertRaisesRegex(ValueError, "6 runtime checks failed"):
                check_runtimes(root, name, counts, applications, [java])
            result = json.loads((root / "runtimes.json").read_text())
            self.assertEqual(result["purpose"], "control-only")
            self.assertEqual(result["failures"], 6)
            self.assertEqual(len(result["runs"]), 12)
            for row in result["runs"]:
                original = root / row["version"] / name / row["mode"] / "application.log"
                self.assertEqual(row["baseline"], file_hash(original))
                self.assertEqual(row["sha256"], file_hash(root / row["log"]))
                self.assertEqual(row["status"], "ok" if row["layout"] == "directory" else "different_output")

    def test_errors_are_distinct_from_a_behavioral_difference(self):
        with TemporaryDirectory() as work:
            log = Path(work) / "application.log"
            self.assertEqual(observe([str(log)], log, 1, "key|ok")["status"], "launch_error")
            self.assertEqual(observe([sys.executable, "-c", "raise SystemExit(4)"], log, 10, "key|ok"),
                             {"status": "application_error", "exit": 4})
            self.assertEqual(observe([sys.executable, "-c", "print('wrong')"], log, 10, "key|ok"),
                             {"status": "invalid_output"})
            with patch("compiler_oracle_runtimes.execute", side_effect=subprocess.TimeoutExpired("java", 1)):
                self.assertEqual(observe(["java"], log, 1, "key|ok"), {"status": "timed_out"})
