"""Compare reflection behavior with Full and the same index on both runtime classpaths."""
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


def compile_module(cp, source, output, plugin, launch, libraries=()):
    log = output.with_suffix(".log")
    if compile_source(cp, source, output, log, plugin, libraries, launch=launch):
        raise RuntimeError(log.read_text())
    if plugin and not register_providers(output):
        raise ValueError(f"Missing generated provider in {output}")


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("config", type=Path)
    parser.add_argument("fixture", nargs="?", default="OwnerBound",
                        choices=("OwnerBound", "OmittedVararg", "BridgeDefault", "InheritedAny", "NestedValue",
                                 "WideCounts", "ExtensionOrder", "ThreadMembers", "ZoneTypes", "WrapperEntry",
                                 "TypeLabels"))
    parser.add_argument("--disable-passes", action="store_true", help="Disable all optional Reflekt optimizations")
    parser.add_argument("--split-parent", action="store_true",
                        help="Compile Entry separately for InheritedAny, indexing it on both plugin classpaths")
    args = parser.parse_args()
    if args.split_parent and args.fixture != "InheritedAny":
        parser.error("--split-parent requires InheritedAny")
    paths, _ = inputs(args.config)
    fixture = Path(__file__).with_name(args.fixture)
    source = fixture if fixture.is_dir() else fixture.with_suffix(".kt")
    mismatch = False
    with TemporaryDirectory() as work:
        for version in VERSIONS:
            cp = paths[version]
            samples = {}
            for name, plugin in [("Full", None), ("index", args.jar)]:
                output = Path(work) / version / name
                output.parent.mkdir(exist_ok=True)
                launch = without_passes if plugin and args.disable_passes else execute
                libraries = []
                if args.split_parent:
                    parent = output.with_name(name + "-parent")
                    compile_module(cp, fixture / "Entry.kt", parent, plugin, launch)
                    libraries.append(str(parent))
                child = fixture / "InheritedAny.kt" if args.split_parent else source
                compile_module(cp, child, output, plugin, launch, libraries)
                for full in ([False, True] if plugin else [True]):
                    label = "index+Full" if plugin and full else name
                    runtime = [str(output), *libraries, cp["runtime"], cp["dsl"]]
                    if full:
                        runtime.append(cp["full"])
                    command = [*JVM, "-Xverify:all", "-Xmx512m", "-cp", os.pathsep.join(runtime),
                               f"boundary.{args.fixture}Kt"]
                    observed = []
                    for _ in range(2):
                        run = subprocess.run(command, stdout=subprocess.PIPE, text=True, timeout=30)
                        if run.returncode:
                            # Keep stderr and finish the other classpaths, even when both indexed runs fail.
                            mismatch = True
                            observed.append(f"exit {run.returncode}")
                        else:
                            observed.append(run.stdout.strip())
                    if not observed[0] or observed[0] != observed[1]:
                        raise ValueError(f"Unstable {version} {label}: {observed}")
                    samples[label] = observed[0]
            print(version, samples)
            mismatch |= len(set(samples.values())) > 1
    return int(mismatch)


if __name__ == "__main__":
    sys.exit(main())
