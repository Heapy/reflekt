from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from architecture_controls import verify


class ArchitectureControlsTest(unittest.TestCase):
    command = 'integration/optimizations.sh "$version" all FIRST SECOND'
    controls = {"FIRST": ("one",), "SECOND": ("two",)}

    def test_consumers_can_run_the_complete_optimization_matrix_separately(self):
        from optimization_matrix import PASSES
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            source = root / "integration"
            (source / "scenarios").mkdir(parents=True)
            for name in ("check.sh", "sync_consumer.py", "gradle_preflight.py"):
                shutil.copy2(Path(__file__).with_name(name), source)
            wrapper = root / "gradlew"
            wrapper.write_text('#!/bin/bash\n[[ "$*" == *" help" ]] || { echo "$*"; exit 91; }\n')
            wrapper.chmod(0o755)
            matrix = source / "optimizations.sh"
            matrix.write_text("""#!/bin/bash
set -eu
folder=build/consumer-$1
grep -q stale "$folder/oracle.txt"
grep -q stale "$folder/lite-false.txt"
grep -q removedFunction "$folder/scenarios/Removed.kt"
echo "$@" > matrix
exit 92
""")
            matrix.chmod(0o755)
            for args, code in (([], 1), (["consumer"], 1), (["invalid"], 2), (["optimizations"], 92)):
                with self.subTest(args=args):
                    result = subprocess.run(["bash", "integration/check.sh", "2.5.0", *args], cwd=root,
                                            text=True, capture_output=True)
                    self.assertEqual(code, result.returncode, result.stdout + result.stderr)
                    if code == 1:
                        self.assertIn(":minimal:run", result.stdout)
                    if code == 92:
                        self.assertEqual(["2.5.0", "all", *PASSES], (root / "matrix").read_text().split())

    def test_requires_an_executable_control_for_each_option(self):
        verify(set(self.controls), self.controls, self.command)
        for mutant in ("all", "FIRST FIRST", "FIRST # SECOND", "FIRST SECOND OTHER"):
            with self.subTest(mutant), self.assertRaisesRegex(ValueError, "integration"):
                verify(set(self.controls), self.controls, self.command.replace("FIRST SECOND", mutant))

    def test_rejects_an_empty_benchmark_or_new_option(self):
        with self.assertRaisesRegex(ValueError, "performance"):
            verify(set(self.controls), dict(self.controls, FIRST=()), self.command)
        with self.assertRaisesRegex(ValueError, "performance"):
            verify(set(self.controls) | {"OTHER"}, self.controls, self.command)

    def test_isolation_controls_use_the_published_pass_order(self):
        from optimization_matrix import PASSES, variants
        matrix = variants()
        self.assertEqual(list(PASSES), matrix["enabled"])
        self.assertEqual([], matrix["disabled"])
        self.assertEqual(2 + len(PASSES), len(matrix))
        for omitted in PASSES:
            self.assertEqual([name for name in PASSES if name != omitted], matrix["without_" + omitted])
        matrix["enabled"].clear()
        self.assertEqual(list(PASSES), variants()["enabled"])
