"""Release probes must leave enough Metaspace for the first old-format producer."""
from pathlib import Path
import shlex
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from . import KOTLIN, ROOT, examples, gradle, migration


class ProcessTest(unittest.TestCase):
    def test_native_error_remains_visible_even_when_gradle_exits_successfully(self):
        def diagnostic(command, *, stdout, **kwargs):
            stdout.write(f"> Configure project :catalog\ne: {error}\nBUILD SUCCESSFUL\n".encode())
            return subprocess.CompletedProcess(command, 0)

        for error in ("Deprecated Kotlin/Native Host", "The host platform is not supported by Kotlin/Native",
                      "Kotlin Multiplatform publishing is disabled"):
            with self.subTest(error=error), tempfile.TemporaryDirectory() as work, patch.object(subprocess, "run", diagnostic):
                root = Path(work)
                with self.assertRaisesRegex(AssertionError, error):
                    gradle(root, root / "portable.log", "publishAllPublicationsToFixtureRepository")

    def test_portable_publications_cannot_select_an_intel_host(self):
        release = (ROOT / ".github/workflows/release-verification.yml").read_text()
        self.assertIn("matrix.target == 'portable'", release)
        self.assertNotIn("-intel", release)

    def test_public_java_handle_is_called_by_a_java_consumer_without_full(self):
        with tempfile.TemporaryDirectory() as work, patch.object(examples, "gradle", side_effect=InterruptedError):
            root = Path(work)
            with self.assertRaises(InterruptedError):
                examples.consumer(root, root / "repo", KOTLIN[0])
            sample = root / f"examples-{KOTLIN[0]}" / "javaHandle"
            kotlin = (sample / "src/main/kotlin/Main.kt").read_text()
            java = (sample / "src/main/java/JavaBridge.java").read_text()
            self.assertIn(examples.examples()["java_handle"], kotlin)
            self.assertIn("JavaBridge.call(handle, Widget())", kotlin)
            self.assertIn("handle.call(receiver)", java)
            self.assertNotIn("fallback.set(true)", (sample / "build.gradle.kts").read_text())

    def test_examples_do_not_reuse_the_migration_daemon(self):
        for run in (examples.consumer, examples.portable_consumer):
            with self.subTest(sample=run.__name__), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                with patch.object(examples, "gradle", side_effect=InterruptedError) as launch:
                    with self.assertRaises(InterruptedError):
                        run(root, root / "repo", KOTLIN[0])
                self.assertIn("--no-daemon", launch.call_args.args)

    def test_upgrade_builds_share_a_dedicated_metaspace_budget(self):
        with tempfile.TemporaryDirectory() as work, patch.object(migration, "gradle", side_effect=InterruptedError):
            def profile(run, kotlin):
                root = Path(work) / f"build {run}"
                with self.assertRaises(InterruptedError):
                    migration.migrate(root, kotlin, 27, root / "previous", root / "current")
                area = root / f"migration-{kotlin}"
                profiles = []
                for name in ("domain", "app"):
                    props = area / name / "gradle.properties"
                    self.assertTrue(props.is_file(), props)
                    values = dict(line.split("=", 1) for line in props.read_text().splitlines())
                    profiles.append(values["org.gradle.jvmargs"])
                self.assertEqual(profiles[0], profiles[1])
                self.assertIn("-XX:MaxMetaspaceSize=512m", profiles[0])
                scratch = area / "tmp"
                self.assertTrue(scratch.is_dir())
                self.assertIn(f"-Djava.io.tmpdir={scratch.resolve().as_posix()}", shlex.split(profiles[0]))
                return profiles[0]

            first = profile(1, KOTLIN[0])
            self.assertNotEqual(first, profile(1, KOTLIN[1]))
            self.assertNotEqual(first, profile(2, KOTLIN[0]))

    def test_successful_publication_cannot_hide_metaspace_exhaustion(self):
        def expire(command, *, stdout, **kwargs):
            stdout.write(b"The Daemon will expire after the build after running out of JVM Metaspace.\n"
                         b"BUILD SUCCESSFUL\n")
            return subprocess.CompletedProcess(command, 0)

        with tempfile.TemporaryDirectory() as work, patch.object(subprocess, "run", expire):
            root = Path(work)
            with self.assertRaisesRegex(AssertionError, "Metaspace"):
                gradle(root, root / "producer.log", "publishSamplePublicationToTestRepository")
