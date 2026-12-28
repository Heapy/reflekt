"""Exercise the audit entry point through writing and replaying both suites."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import platform
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from allocation_samples import read_allocations
import benchmark_allocations as audit
from test_allocation_diagnostics import process_evidence


class AllocationWorkflowTest(unittest.TestCase):
    def test_collection_and_replay(self):
        for profile in audit.PROFILES:
            with self.subTest(profile=profile), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                expected = provision(root, profile)
                argv = ["benchmark_allocations", "--baseline", str(root / "before"),
                        "--output", str(root), "--profile", profile]
                # Replace only the external checkout, build and Java process boundaries.
                java = SimpleNamespace(check_output=counters, run=capture, STDOUT=None)
                with patch.object(sys, "argv", argv), redirect_stdout(io.StringIO()), patch.multiple(
                    audit, ROOT=root / "after", inputs=lambda path: expected[path.name]["identity"],
                    verify_inputs=lambda identity, path: self.assertEqual(expected[path.name]["identity"], identity),
                    prepare=prepare, subprocess=java,
                ):
                    audit.main()
                output = root / "allocations"
                report = json.loads((output / "measurements.json").read_text())
                trials = read_allocations(report, expected, profile)
                self.assertEqual(len(trials), 36)
                if profile == "standard":
                    audit.diagnostics.verify(output, report)
                    self.assertEqual(32, len(report["diagnostics"]))
                else:
                    self.assertNotIn("diagnostics", report)
                    self.assertEqual([], list(output.glob("*.targets")))


def provision(root, profile):
    runs = {}
    for offset, side in enumerate(("before", "after")):
        project = root / side / "integration/api-benchmarks/src"
        for source in ("main/java/perf/AllocationProbe.java", "dispatch/java/perf/DispatchAllocationProbe.java"):
            (project / source).parent.mkdir(parents=True)
            (project / source).touch()
        (project / "dispatch/kotlin/perf").mkdir(parents=True)
        run = runs[side] = dict(identity=dict(revision=side, dirty=False), allocationInputs={},
                               platform=f"{platform.system()} {platform.machine()}", java="jdk")
        for suite in ("api", "dispatch"):
            dest = root / side / suite
            dest.mkdir()
            warm = {}
            for engine in audit.ENGINES:
                warm[engine] = {}
                jars = dest / engine
                jars.mkdir()
                (jars / "api-benchmarks.jar").write_text(f"{suite}-{engine}")
                (jars / "runtime.jar").write_text(f"{suite}-{side}-{engine}")
                entries = audit.resolved_jars(classpath(jars))
                for operation in sorted(audit.OPERATIONS[suite]):
                    gc = offset + len(run["allocationInputs"]) * 2
                    warm[engine][operation] = {"bytes": gc}
                    run["allocationInputs"][suite, engine, operation] = (entries, gc)
            measurement = dict(**run["identity"], profile=profile, platform=run["platform"],
                               java=run["java"], suite=suite, warm=warm)
            (dest / "measurements.json").write_text(json.dumps(measurement))
    return runs


def classpath(jars):
    return os.pathsep.join(str(jars / name) for name in ("api-benchmarks.jar", "runtime.jar"))


def prepare(project, suite, engine, folder, measurement):
    cp = classpath(folder / engine)
    return cp, audit.resolved_jars(cp)


def counters(args, **kwargs):
    if args[-1] == "-version":
        return "jdk"
    count, _, batches = args[-3:]
    return f"4096 0 327680 {count}" + " 0" * int(batches)


def capture(args, stdout, **kwargs):
    option, _, cp, _, driver, operation, _, _, _, tag = args[-10:]
    suite = next(key for key, name in audit.DRIVERS.items() if name == driver)
    log, actual = process_evidence(1, suite, operation, tag, Path(cp.split(os.pathsep)[0]).name)
    Path(option.split(":file=")[1].split(":pid,")[0]).write_text("\n".join(log))
    print(*actual, sep="\n", file=stdout)
