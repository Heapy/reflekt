import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from stress import verify_incremental
from sync_consumer import sync


class ConsumerTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.source = self.root / "integration"
        self.project = self.root / "build/consumer-2.5.0"
        (self.source / "scenarios").mkdir(parents=True)
        (self.source / "scenarios/TypeShapes.kt").touch()
        (self.source / "settings.gradle.kts").write_text('include("app")')
        (self.source / "build").mkdir()
        (self.source / "build/Ignored.kt").touch()

    def test_removed_sources_and_generated_modules_never_survive_a_copy(self):
        sync(self.project, self.root)
        self.assertTrue((self.project / "scenarios/TypeShapes.kt").exists())
        self.assertFalse((self.project / "build").exists())
        (self.source / "scenarios/TypeShapes.kt").unlink()
        (self.project / "scenarios/Generated.kt").touch()
        (self.project / "settings.gradle.kts").write_text('include("old")')
        (self.project / "old").mkdir()
        (self.project / "old/build.gradle.kts").touch()
        (self.project / "scenarios/build").mkdir()
        (self.project / "scenarios/build/state").touch()
        (self.project / ".gradle").mkdir()
        sync(self.project, self.root)
        self.assertFalse(list(self.project.rglob("*.kt")))
        self.assertEqual('include("app")', (self.project / "settings.gradle.kts").read_text())
        self.assertFalse((self.project / "old").exists())
        self.assertTrue((self.project / ".gradle").is_dir())
        self.assertTrue((self.project / "scenarios/build/state").is_file())

    def test_only_disposable_project_directories_can_be_pruned(self):
        self.project.parent.mkdir()
        self.project.symlink_to(self.source)
        for folder in (self.source, self.project.parent / "repo", self.project):
            with self.subTest(folder=folder), self.assertRaises(ValueError):
                sync(folder, self.root)
        self.assertTrue((self.source / "scenarios/TypeShapes.kt").is_file())

    def test_legacy_mismatch_must_name_the_exact_classpath_root_and_service(self):
        for script in ("sync_consumer.py", "index-compatibility.sh"):
            shutil.copy2(Path(__file__).with_name(script), self.source)
        (self.source / "minimal").mkdir()
        wrapper = self.root / "gradlew"
        wrapper.write_text("""#!/usr/bin/env bash
set -eu
for arg in "$@"; do
    if [[ "$arg" == -Plegacy=* ]]; then owner=${arg#*=}; fi
done
service=$EXPECTED
if [[ "$owner" == "$REPLACE" ]]; then owner=$WITH; service=$SERVICE; fi
echo "> Reflekt index format mismatch in $(cd "$2/minimal" && pwd -P)/$owner ($service). Expected 30, found unversioned."
exit 1
""")
        wrapper.chmod(0o755)
        service = "META-INF/services/io.heapy.reflekt.ReflektIndex"
        for source, replacement, descriptor in (("", "", ""), ("legacy", "stale", service),
                                                 ("legacy", "legacy.jar", service),
                                                 ("legacy.jar", "legacy.jar.old", service),
                                                 ("legacy", "legacy", service + ".other")):
            with self.subTest(source=source, replacement=replacement, descriptor=descriptor):
                result = subprocess.run(["bash", "integration/index-compatibility.sh"], cwd=self.root,
                                        env=dict(os.environ, REPLACE=source, WITH=replacement, SERVICE=descriptor,
                                                 EXPECTED=service),
                                        capture_output=True, text=True)
                self.assertEqual(not source, result.returncode == 0, result.stdout + result.stderr)


class StressTest(unittest.TestCase):
    def test_only_changed_files_are_recompiled(self):
        files = ("    stress/src/main/kotlin/Main.kt <- modified\n"
                 "    stress/src/main/kotlin/Members.kt <- modified\n")
        cases = ("members", "table")
        report = files + "Incremental compilation completed\n"
        verify_incremental(report, cases)
        for bad in (files, report.replace("Members.kt", "Other.kt"),
                    report + "    stress/src/main/kotlin/Table.kt <- modified\n"):
            with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                verify_incremental(bad, cases)
