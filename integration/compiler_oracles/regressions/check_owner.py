"""Compare generic owner behavior with Full and the same index on both runtime classpaths."""
from argparse import ArgumentParser
from pathlib import Path
import os
import subprocess
import sys
from tempfile import TemporaryDirectory

from compiler_audit import compile_source, register_providers
from compiler_campaign import inputs
from compiler_mutation.plan import VERSIONS
from compiler_mutation.runner import JVM, execute
from compiler_oracle_modes import options


def without_passes(command, log, timeout):
    return execute(options(command, True, "REPORT"), log, timeout)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("config", type=Path)
    parser.add_argument("fixture", nargs="?", default="OwnerBound",
                        choices=("OwnerBound", "OmittedVararg", "BridgeDefault", "InheritedAny"))
    parser.add_argument("--disable-passes", action="store_true", help="Disable all optional Reflekt optimizations")
    args = parser.parse_args()
    paths, _ = inputs(args.config)
    source = Path(__file__).with_name(args.fixture + ".kt")
    mismatch = False
    with TemporaryDirectory() as work:
        for version in VERSIONS:
            cp = paths[version]
            samples = {}
            for name, plugin in [("Full", None), ("index", args.jar)]:
                output = Path(work) / version / name
                output.parent.mkdir(exist_ok=True)
                log = output.with_suffix(".log")
                launch = without_passes if plugin and args.disable_passes else execute
                if compile_source(cp, source, output, log, plugin, launch=launch):
                    raise RuntimeError(log.read_text())
                if plugin and not register_providers(output):
                    raise ValueError("Missing generated provider")
                for full in ([False, True] if plugin else [True]):
                    label = "index+Full" if plugin and full else name
                    runtime = [str(output), cp["runtime"], cp["dsl"]]
                    if full:
                        runtime.append(cp["full"])
                    command = [*JVM, "-Xverify:all", "-Xmx512m", "-cp", os.pathsep.join(runtime),
                               f"boundary.{args.fixture}Kt"]
                    observed = [subprocess.check_output(command, text=True, timeout=30).strip() for _ in range(2)]
                    if not observed[0] or observed[0] != observed[1]:
                        raise ValueError(f"Unstable {version} {label}: {observed}")
                    samples[label] = observed[0]
            print(version, samples)
            mismatch |= len(set(samples.values())) > 1
    return int(mismatch)


if __name__ == "__main__":
    sys.exit(main())
