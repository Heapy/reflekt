import contextlib
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import benchmark
import benchmark_matrix


class PreparationTest(unittest.TestCase):
    def test_late_dependency_failure_precedes_any_measurements(self):
        engines = ("reflekt", "full", "lite")
        events = []

        def prepare(project, engine, *args, published):
            events.append(engine)
            if engine == "lite":
                raise OSError("Unresolved dependency")
            return engine, {}

        def measure(*args):
            events.append("measured")
            return []

        with tempfile.TemporaryDirectory() as path, contextlib.ExitStack() as stack:
            for name, value in {
                "inputs": lambda: {"published": {}}, "OUTPUT": Path(path), "arities": lambda project: None,
                "consumer": lambda prefix: contextlib.nullcontext(path), "prepare_api": prepare,
                "jmh": measure, "verify_inputs": lambda inputs: None, "summary": lambda report: None,
            }.items():
                stack.enter_context(patch.object(benchmark_matrix, name, value))
            stack.enter_context(patch.object(sys, "argv", ["matrix", "--suite", "calls", "--engines", *engines]))
            with self.assertRaisesRegex(OSError, "Unresolved dependency"):
                benchmark_matrix.main()
        self.assertEqual(list(engines), events)

    def test_retry_only_dependency_throttling_during_preparation(self):
        code = """
import sys
from pathlib import Path
stamp = Path(sys.argv[1])
stamp.write_text((stamp.read_text() if stamp.exists() else '') + 'x')
if len(stamp.read_text()) <= int(sys.argv[2]):
    print(sys.argv[3])
    raise SystemExit(24)
"""
        throttled = "Received status code 429 from server: Too Many Requests"
        with tempfile.TemporaryDirectory() as path:
            def attempt(tag, failures, message):
                target = Path(path) / tag
                with contextlib.redirect_stdout(io.StringIO()):
                    benchmark.prepare_classpath([sys.executable, "-c", code, target, str(failures), message], waits=(0, 0))

            attempt("success", 1, throttled)
            self.assertEqual("xx", (Path(path) / "success").read_text())
            for tag, message, count in (("persistent", throttled, 3), ("compile", "e: Type mismatch", 1)):
                with self.assertRaises(subprocess.CalledProcessError) as failure:
                    attempt(tag, 4, message)
                self.assertEqual(24, failure.exception.returncode)
                self.assertEqual("x" * count, (Path(path) / tag).read_text())
