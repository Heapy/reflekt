"""Verify JMH GC measurements independently with per-thread allocation counters."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import platform
import shutil
import subprocess

import allocation_diagnostics as diagnostics
from benchmark import JAVA, PROFILES, endpoints, gradle
from benchmark_inputs import ROOT, consumer, inputs, resolved_jars, verified_sizes, verify_inputs
from benchmark_workload import dependencies
from allocation_samples import BATCHES, parse_batches
from compare_budgets import ENGINES, allocation_change as compare
from export_benchmarks import OPERATIONS

DRIVERS = {"api": "perf.AllocationProbe", "dispatch": "perf.DispatchAllocationProbe"}


def check_inputs(report, identity, suite, profile, java, host):
    expected = dict(**identity, java=java, suite=suite, profile=profile, platform=host)
    if any(report.get(k, False) != v for k, v in expected.items()):
        raise ValueError(f"Different JMH inputs for {identity['revision']} {suite}")
    if profile == "standard" and identity["dirty"]:
        raise ValueError("A dirty checkout cannot produce allocation verdicts")


def prepare(project, suite, engine, folder, report):
    dispatch = suite == "dispatch"
    gradle(project, "api-benchmarks", "clean", "benchmarkClasspath", engine=engine, dispatch=dispatch)
    cp = (project / "api-benchmarks/build" / engine / "classpath.txt").read_text()
    entries = resolved_jars(cp)
    verified_sizes(entries, report["published"])
    expected = report["artifacts"][engine]
    dependencies(report["workload"], expected, report)
    # The probe classes are added to the baseline application, outside the measured workload.
    if "classpath" not in expected or entries[1:] != expected["classpath"][1:]:
        raise ValueError(f"Dependency mismatch with JMH for {engine} {suite}")
    classes = ["perf.Route"] if dispatch else ["perf.Workload", "perf.WorkloadKt"]
    code = subprocess.check_output(["javap", "-c", "-p", "-classpath", cp, "perf.ApiKt", *classes], text=True)
    if code != (folder / f"{engine}.bytecode.txt").read_text():
        raise ValueError(f"Call sites changed since JMH for {engine} {suite}")
    subprocess.run([*JAVA, "-cp", cp, "perf.ApiCalls", engine], check=True)
    return cp, entries


def probe(classpaths, suite, engine, operation, profile, output, report):
    count, warmups, batches = BATCHES[profile]
    results = {key: [] for key in classpaths}
    order = list(classpaths)
    arguments = {key: ["-cp", cp, DRIVERS[suite], operation, str(count), str(warmups), str(batches)]
                 for key, cp in classpaths.items()}
    for _ in range(PROFILES[profile][0]):
        for key in order:
            raw = subprocess.check_output([*JAVA, *arguments[key]], text=True, timeout=180)
            sample = parse_batches(raw, batches)
            if sample["operations"] != count:
                raise ValueError("Wrong number of operations in a thread allocation batch")
            results[key].append(sample)
        order.reverse()
    if profile == "standard" and engine in diagnostics.ENGINES and operation in diagnostics.ACTIONS:
        # JVM compilation threads must not interleave their output with the caller's counters.
        for key, args in arguments.items():
            capture(output, report, key, suite, engine, operation, args)
    return results


def capture(output, report, side, suite, engine, operation, args):
    base = output / f"{side}-{suite}-{engine}-{operation}"
    if args[2:] != [DRIVERS[suite], operation, *map(str, BATCHES["standard"])]:
        raise ValueError(f"Different diagnostic driver or arguments for {base}")
    if resolved_jars(args[1]) != report["classpaths"][suite][engine][side]:
        raise ValueError(f"Different diagnostic classpath for {base}")
    tag = diagnostics.identity(report, side, suite, engine, operation)
    options = f"-Xlog:{diagnostics.LOG}:file={base}.inlining.log:pid,tags:filecount=0"
    with base.with_suffix(".targets").open("w") as raw:
        subprocess.run([*JAVA, options, *args[:2], "perf.AllocationTargets", *args[2:], tag], stdout=raw, check=True, timeout=180)


def summary(rows, profile):
    count, warmups, batches = BATCHES[profile]
    lines = ["## Thread allocation cross-check", "",
             f"{profile} profile, {PROFILES[profile][0]} fresh JVMs per operation, {warmups} warm-up "
             f"and {batches} measured batches of {count:,} operations each.",
             "JMH GC counters include background activity. ThreadMXBean counts the calling thread only. "
             "Each process checks a zero-allocation control and escaping byte arrays with a 64-byte payload. "
             "Volatile result stores can change JIT decisions. Compare within each harness on this runner. "
             "CPU load and JIT timing can affect the measurements. See cpu.txt for host details. "
             "Intervals use independent JVM fork means. The budget summary reports both +0 B/op checks independently.", "",
             "| Operation | JMH before | JMH after | Thread before | Thread after | 95% delta | +0 B/op |",
             "| --- | ---: | ---: | ---: | ---: | ---: | --- |"]
    for row in rows:
        bounds = row["interval"]
        interval = "–" if bounds is None else " … ".join(f"{n:+.5g}" for n in dict.fromkeys(bounds))
        lines.append(f"| {row['suite']} · {row['engine']} {row['operation']} | "
                     f"{row['gc']['before']:.9g} | {row['gc']['after']:.9g} | "
                     f"{row['before']:.9g} | {row['after']:.9g} | {interval} | {row['verdict']} |")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    args = parser.parse_args()
    output = args.output.resolve() / "allocations"
    output.mkdir(parents=True, exist_ok=True)
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    info = {key: inputs(root) for key, root in roots.items()}
    java = subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip()
    host = f"{platform.system()} {platform.machine()}"
    rows, artifacts = [], {}
    report = dict(revisions=info, java=java, platform=host, jvmArgs=JAVA[1:], profile=args.profile,
                  settings=BATCHES[args.profile], results=rows, classpaths=artifacts)
    for suite in DRIVERS:
        with ExitStack() as stack:
            artifacts[suite] = {}
            projects = {key: stack.enter_context(consumer("alloc-", root)) for key, root in roots.items()}
            for path in ("main/java/perf/AllocationProbe.java", "dispatch/java/perf/DispatchAllocationProbe.java"):
                source = Path("api-benchmarks/src") / path
                shutil.copyfile(projects["after"] / source, projects["before"] / source)
            if args.profile == "standard":
                for project in projects.values():
                    shutil.copyfile(Path(__file__).with_name("AllocationTargets.java"),
                                    project / "api-benchmarks/src/main/java/perf/AllocationTargets.java")
            folders = {key: args.output.resolve() / key / suite for key in roots}
            reports = {}
            for key, project in projects.items():
                if suite == "dispatch":
                    endpoints(project)
                report = json.loads((folders[key] / "measurements.json").read_text())
                check_inputs(report, info[key], suite, args.profile, java, host)
                reports[key] = report
            for engine in ENGINES:
                paths = {}
                entries = artifacts[suite][engine] = {}
                for key, project in projects.items():
                    paths[key], entries[key] = prepare(project, suite, engine, folders[key], reports[key])
                for name in sorted(OPERATIONS[suite]):
                    raw = probe(paths, suite, engine, name, args.profile, output, report)
                    result = compare(raw["before"], raw["after"], args.profile)
                    gc = {key: report["warm"][engine][name]["bytes"] for key, report in reports.items()}
                    rows.append(dict(suite=suite, engine=engine, operation=name, gc=gc, forks=raw, **result))
                    print(suite, engine, name, result["verdict"])
    for key, root in roots.items():
        verify_inputs(info[key], root)
    if args.profile == "standard":
        report["diagnostics"] = diagnostics.collect(output, report)
    (output / "measurements.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n")
    (output / "summary.md").write_text(summary(rows, args.profile))


if __name__ == "__main__":
    main()
