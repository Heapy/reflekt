"""Interleave clean and one-file builds of two revisions in independently warmed Gradle JVMs."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import platform
import subprocess

from benchmark_inputs import ROOT, consumer, inputs, verify_inputs
from benchmark_scale import build, footprint, write_model
from benchmark_workload import dependencies, require_same, workload

# Classes, excluded warm-up rounds, measured rounds
PROFILES = {"standard": (500, 5, 11), "quick": (500, 2, 3), "smoke": (3, 1, 1)}
ENGINES = ("full", "reflekt")


def trial_order(trial):
    # Rotate the first condition. Reverse every other pair to balance which revision runs first.
    cycle = (("before", "full"), ("after", "full"), ("before", "reflekt"), ("after", "reflekt"))
    return [cycle[(trial + (-step if trial % 2 else step)) % len(cycle)] for step in range(len(cycle))]


def check_daemons(pids, revision, pid):
    if pids.setdefault(revision, pid) != pid:
        raise ValueError(f"Gradle daemon restart during {revision} measurements")
    if len(set(pids.values())) != len(pids):
        raise ValueError("Gradle daemon shared between revisions")


def configure(project, output, count):
    # An absolute log destination is also a distinct, verifiable daemon selection argument.
    with (project / "gradle.properties").open("a") as out:
        out.write('\norg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8 -XX:ReservedCodeCacheSize=512m '
                  f'"-Xlog:codecache=warning:file={output}/codecache-%p.txt"\n')
    with (project / "settings.gradle.kts").open("a") as out:
        out.write('\nfile("gradle.pid").writeText(ProcessHandle.current().pid().toString())\n')
    source = project / "scale/src/main/kotlin"
    write_model(source, "Sample")
    for i in range(1, count):
        write_model(source, f"Extra{i}")


def measure(projects, folders, profile, info):
    count, warmups, repeats = PROFILES[profile]
    pids, results = {}, {}
    for key, project in projects.items():
        folders[key].mkdir(parents=True, exist_ok=True)
        configure(project, folders[key], count)
        results[key] = {engine: {"clean": [], "incremental": []} for engine in ENGINES}
    work = require_same({key: workload(project, "scale") for key, project in projects.items()})
    for trial in range(-warmups, repeats):
        if trial == 0:
            for engine in ENGINES:
                require_same({key: dependencies(work, result[engine], info[key])
                              for key, result in results.items()})
        for key, engine in trial_order(trial):
            project, row = projects[key], results[key][engine]
            source = project / "scale/src/main/kotlin"
            write_model(source, "Sample")
            baseline, clean = build(project, engine, True, None, row, info[key]["published"])
            check_daemons(pids, key, int((project / "gradle.pid").read_text()))
            size = footprint(baseline[0], engine, count, allow_legacy=key == "before")
            if row.setdefault("size", size) != size:
                raise RuntimeError(f"Unstable build output for {key} {engine}")
            write_model(source, "Sample", True)
            _, edit = build(project, engine, False, None, row, info[key]["published"])
            check_daemons(pids, key, int((project / "gradle.pid").read_text()))
            print(f"{key} PID {pids[key]} {engine} trial {trial}, Kotlin {clean['kotlinMs']:.0f} ms clean, "
                  f"{edit['kotlinMs']:.0f} ms incremental")
            if trial >= 0:
                row["clean"].append(clean)
                row["incremental"].append(edit)
    return results, pids, work


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    args = parser.parse_args()
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    folders = {key: args.output.resolve() / key / "scale" for key in roots}
    info = {key: inputs(root) for key, root in roots.items()}
    env = dict(java=subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
               platform=f"{platform.system()} {platform.machine()}")
    count, warmups, _ = PROFILES[args.profile]
    with ExitStack() as stack:
        projects = {key: stack.enter_context(consumer("pair-", root)) for key, root in roots.items()}
        results, pids, work = measure(projects, folders, args.profile, info)
    for key, root in roots.items():
        verify_inputs(info[key], root)
    for key, path in folders.items():
        report = dict(**info[key], **env, workload=work, daemon=pids[key], warmups=warmups, results={count: results[key]})
        (path / "measurements.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n")


if __name__ == "__main__":
    main()
