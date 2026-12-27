"""Exercise the actual wrapper transfer loop without a network or an installed distribution."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

PROJECT = Path(__file__).resolve().parents[1]


class DistributionTest(unittest.TestCase):
    def test_only_transfers_are_retried_and_checksums_are_still_enforced(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder).resolve()
            shutil.copytree(PROJECT / "gradle/wrapper", root / "gradle/wrapper")
            for script in ("gradlew", "gradlew.bat"):
                shutil.copy2(PROJECT / script, root / script)
                self.assertIn("gradle/wrapper/gradle-wrapper.jar", (root / script).read_text().replace("\\", "/"))
            executable = root / ("gradlew.bat" if os.name == "nt" else "gradlew")
            props = root / "gradle/wrapper/gradle-wrapper.properties"
            original = props.read_text()
            checksum = re.search(r"^distributionSha256Sum=([a-f0-9]{64})$", original, re.M)
            self.assertIsNotNone(checksum)
            self.assertIn("networkTimeout=60000", original)
            self.assertIn("validateDistributionUrl=true", original)

            def fetch(file):
                # Point this disposable wrapper at a missing or damaged file. Keep the pinned SHA.
                props.write_text(re.sub(r"^distributionUrl=.+$", "distributionUrl=" + file.as_uri(), original, flags=re.M))
                result = subprocess.run([executable, "--version"], cwd=root,
                                        env=dict(os.environ, GRADLE_USER_HOME=str(root / "home")),
                                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=30)
                self.assertNotEqual(0, result.returncode, result.stdout)
                return result.stdout

            missing = fetch(root / "missing.zip")
            self.assertEqual(["1/3", "2/3", "3/3"], re.findall(r"Attempt (\d+/\d+) failed", missing), missing)
            broken = root / "damaged.zip"
            broken.write_bytes(b"not a Gradle distribution")
            rejected = fetch(broken)
            self.assertIn("Verification of Gradle distribution failed", rejected)
            self.assertIn(f"Expected checksum: '{checksum[1]}'", rejected)
            self.assertEqual(1, rejected.count("Downloading "), rejected)
