"""Run the owner-bound regression against Full and the same index with both runtime classpaths."""
from pathlib import Path
import os
import subprocess
import sys
from tempfile import TemporaryDirectory

from compiler_audit import compile_source, register_providers
from compiler_campaign import inputs
from compiler_mutation.plan import VERSIONS
from compiler_mutation.runner import JVM


def main():
    jar, config = map(Path, sys.argv[1:])
    paths, _ = inputs(config)
    source = Path(__file__).with_name("OwnerBound.kt")
    mismatch = False
    with TemporaryDirectory() as work:
        for version in VERSIONS:
            cp = paths[version]
            samples = {}
            for name, plugin in [("Full", None), ("index", jar)]:
                output = Path(work) / version / name
                output.parent.mkdir(exist_ok=True)
                log = output.with_suffix(".log")
                if compile_source(cp, source, output, log, plugin):
                    raise RuntimeError(log.read_text())
                if plugin and not register_providers(output):
                    raise ValueError("Missing generated provider")
                for full in ([False, True] if plugin else [True]):
                    label = "index+Full" if plugin and full else name
                    runtime = [str(output), cp["runtime"], cp["dsl"]]
                    if full:
                        runtime.append(cp["full"])
                    command = [*JVM, "-Xverify:all", "-Xmx512m", "-cp", os.pathsep.join(runtime), "boundary.OwnerBoundKt"]
                    observed = [subprocess.check_output(command, text=True, timeout=30).strip() for _ in range(2)]
                    if not observed[0] or observed[0] != observed[1]:
                        raise ValueError(f"Unstable {version} {label}: {observed}")
                    samples[label] = observed[0]
            print(version, samples)
            mismatch |= len(set(samples.values())) > 1
    return int(mismatch)


if __name__ == "__main__":
    sys.exit(main())
