"""A broken consumer or malformed Gradle script must never be treated as a transfer failure."""
from contextlib import redirect_stdout
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from gradle_preflight import help_only, throttled_classpath


def failed(details):
    return f"FAILURE: Build failed with an exception.\n\n* What went wrong:\n{details}\n\n* Try:\n> Run with --info.\n"


class PreflightTest(unittest.TestCase):
    def attempts(self, output, retryable, *, failures=1):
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
                help_only([sys.executable, "-c", script], root, retryable, waits=(0, 0))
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
