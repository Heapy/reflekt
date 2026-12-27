"""A broken consumer or malformed Gradle script must never be treated as a transfer failure."""
from contextlib import redirect_stdout
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from gradle_preflight import help_only, missing_marker, throttled_classpath


def failed(details):
    return f"FAILURE: Build failed with an exception.\n\n* What went wrong:\n{details}\n\n* Try:\n> Run with --info.\n"


def marker(version="2.4.21", plugin="org.jetbrains.kotlin.jvm"):
    return failed(f"""Plugin [id: '{plugin}', version: '{version}', apply: false] was not found in any of the following sources:

- Gradle Core Plugins (plugin is not in 'org.gradle' namespace)
- Included Builds (No included builds contain this plugin)
- Plugin Repositories (could not resolve plugin artifact '{plugin}:{plugin}.gradle.plugin:{version}')
  Searched in the following repositories:
    MavenRepo
    Gradle Central Plugin Repository""")


class PreflightTest(unittest.TestCase):
    def attempts(self, output, retryable, *, failures=1, compiler=None):
        script = """
import sys
from pathlib import Path
log=Path("attempts")
with log.open("a") as out:
    print(" ".join(sys.argv[1:]),file=out)
if len(log.read_text().splitlines()) <= int(Path("failures").read_text()):
    print(Path("diagnostic").read_text())
    sys.exit(24)
"""
        with tempfile.TemporaryDirectory() as folder, redirect_stdout(io.StringIO()):
            root = Path(folder)
            (root / "diagnostic").write_text(output)
            (root / "failures").write_text(str(failures))
            outcome = 0
            try:
                help_only([sys.executable, "-c", script], root, retryable, waits=(0, 0), compiler=compiler)
            except subprocess.CalledProcessError as error:
                outcome = error.returncode
            calls = (root / "attempts").read_text().splitlines()
            for call in calls:
                self.assertEqual(call.split()[-1], "help")
                self.assertNotIn("reflektVersion", call)
                self.assertNotIn("publishAllPublications", call)
            return outcome, calls

    def test_publication_setup_retries_only_the_reported_classpath_transfer(self):
        path = "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.7.3/kotlinx-coroutines-core-jvm-1.7.3.jar"
        transfer = failed(f"""A problem occurred configuring project ':runtime'.
> Could not resolve all artifacts for configuration 'classpath'.
   > Could not download kotlinx-coroutines-core-jvm-1.7.3.jar (org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.3)
      > Could not get resource 'https://plugins.gradle.org/m2/{path}'.
         > Could not GET 'https://repo.maven.apache.org/maven2/{path}'.
            > Received status code 429 from server: Too Many Requests""")
        status, calls = self.attempts(transfer, throttled_classpath)
        self.assertEqual((0, 2), (status, len(calls)))
        self.assertEqual(calls[0], calls[1])
        status, calls = self.attempts(transfer, throttled_classpath, failures=4)
        self.assertEqual((24, 3), (status, len(calls)))
        for failure in (transfer.replace("429", "403"), transfer.replace("classpath", "runtimeClasspath"),
                        transfer.replace("repo.maven.apache.org", "example.org"), transfer + transfer,
                        "> Task :compileKotlin FAILED\n" + transfer, "e: bad source\n" + transfer,
                        transfer.replace("Too Many Requests", "Checksum mismatch")):
            with self.subTest(failure=failure[:75]):
                status, calls = self.attempts(failure, throttled_classpath)
                self.assertEqual((24, 1), (status, len(calls)))

    def test_isolated_kotlin_download_has_a_finite_budget(self):
        def retryable(problem):
            return missing_marker(problem, "2.4.21")

        status, calls = self.attempts(marker(), retryable, compiler="2.4.21")
        self.assertEqual((0, 2), (status, len(calls)))
        self.assertNotIn("--refresh-dependencies", calls[0])
        self.assertIn("--refresh-dependencies", calls[1])
        status, calls = self.attempts(marker(plugin="org.jetbrains.kotlin.multiplatform"), retryable, failures=4, compiler="2.4.21")
        self.assertEqual((24, 3), (status, len(calls)))
        for failure in (marker("2.5.0"), marker(plugin="io.heapy.reflekt"), "e: bad source\n" + marker(),
                        "> Task :compileKotlin FAILED\n" + marker(), failed("Unexpected plugin repository"),
                        marker().replace("MavenRepo", "maven(file:/build/repo/)"),
                        marker().replace("    MavenRepo", "    maven(file:/build/repo/)\n    MavenRepo")):
            with self.subTest(failure=failure[:75]):
                status, calls = self.attempts(failure, retryable, compiler="2.4.21")
                self.assertEqual((24, 1), (status, len(calls)))
