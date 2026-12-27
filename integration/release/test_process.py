"""Release probes must leave enough Metaspace for the first old-format producer."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from . import KOTLIN, examples, gradle, migration


class ProcessTest(unittest.TestCase):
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
            root = Path(work)
            with self.assertRaises(InterruptedError):
                migration.migrate(root, KOTLIN[0], 27, root / "previous", root / "current")
            area = root / f"migration-{KOTLIN[0]}"
            profiles = []
            for name in ("domain", "app"):
                props = area / name / "gradle.properties"
                self.assertTrue(props.is_file(), props)
                values = dict(line.split("=", 1) for line in props.read_text().splitlines())
                profiles.append(values["org.gradle.jvmargs"])
            self.assertEqual(profiles[0], profiles[1])
            self.assertIn("-XX:MaxMetaspaceSize=512m", profiles[0])

    def test_successful_publication_cannot_hide_metaspace_exhaustion(self):
        def expire(command, *, stdout, **kwargs):
            stdout.write(b"The Daemon will expire after the build after running out of JVM Metaspace.\n"
                         b"BUILD SUCCESSFUL\n")
            return subprocess.CompletedProcess(command, 0)

        with tempfile.TemporaryDirectory() as work, patch.object(subprocess, "run", expire):
            root = Path(work)
            with self.assertRaisesRegex(AssertionError, "Metaspace"):
                gradle(root, root / "producer.log", "publishSamplePublicationToTestRepository")
