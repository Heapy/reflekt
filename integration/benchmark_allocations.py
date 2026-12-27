"""Verify JMH GC measurements independently with per-thread allocation counters."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import platform
import shutil
from statistics import mean
import subprocess

from benchmark import JAVA, PROFILES, endpoints, gradle
from benchmark_inputs import ROOT, consumer, inputs, resolved_jars, verified_sizes, verify_inputs
from benchmark_workload import dependencies
from compare_budgets import ENGINES, margin, status
from export_benchmarks import OPERATIONS

# Operations per batch, excluded warm-up batches, recorded batches per fork.
BATCHES = {"standard": (262144, 8, 6), "quick": (65536, 4, 4), "smoke": (4096, 2, 2)}
DRIVERS = {"api": "perf.AllocationProbe", "dispatch": "perf.DispatchAllocationProbe"}


def parse_batches(text, batches):
    controls, zero, positive, count, *samples = map(int, text.split())
    if controls != 4096:
        raise ValueError(f"Expected control count from AllocationProbe (4096), got {controls}")
    if zero != 0:
        raise ValueError(f"Expected zero allocation in the primitive store control, got {zero}")
    if positive < controls * 64:
        raise ValueError("Invalid positive allocation control")
    if count <= 0 or len(samples) != batches or any(value < 0 for value in samples):
        raise ValueError("Received incomplete thread allocation batches")
    return dict(controlCount=controls, zeroBytes=zero, positiveBytes=positive, operations=count, bytes=samples)


def compare(before, after, profile):
    if any(len(side) != PROFILES[profile][0] for side in (before, after)):
        raise ValueError("Incomplete fork data")
    a, b = [[mean(f["bytes"]) / f["operations"] for f in side] for side in (before, after)]
    interval = margin(a, b, 1)
    return dict(before=mean(a), after=mean(b), interval=interval,
                verdict=status(interval) if profile == "standard" else "preview")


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


def probe(classpaths, suite, engine, operation, profile, output):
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
    if (profile == "standard" and engine in ("reflekt", "reflektLite")
            and operation in ("read", "invoke", "invokeDefault", "findAndInvoke")):
        # Extra diagnostic processes. Logging can affect compilation and is excluded from all measurements.
        for key, args in arguments.items():
            with (output / f"{key}-{suite}-{engine}-{operation}.inlining.log").open("w") as log:
                subprocess.run([*JAVA, "-XX:+UnlockDiagnosticVMOptions", "-XX:+PrintCompilation",
                                "-XX:+PrintInlining", "-Xlog:gc", *args], stdout=log, check=True, timeout=180)
    return results


def summary(rows, profile):
    count, warmups, batches = BATCHES[profile]
    lines = ["## Thread allocation cross-check", "",
             f"{profile} profile, {PROFILES[profile][0]} fresh JVMs per operation, {warmups} warm-up "
             f"and {batches} measured batches of {count:,} operations each.",
             "JMH GC counters include background activity. ThreadMXBean counts the calling thread only. "
             "Each process checks a zero-allocation control and escaping byte arrays with a 64-byte payload. "
             "Volatile result stores can change JIT decisions. Compare within each harness on this runner. "
             "CPU load and JIT timing can affect the measurements. See cpu.txt for host details. "
             "Intervals use independent JVM fork means. This +0 B/op check leaves JMH verdicts unchanged.", "",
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
    for suite in DRIVERS:
        with ExitStack() as stack:
            artifacts[suite] = {}
            projects = {key: stack.enter_context(consumer("alloc-", root)) for key, root in roots.items()}
            for path in ("main/java/perf/AllocationProbe.java", "dispatch/java/perf/DispatchAllocationProbe.java"):
                source = Path("api-benchmarks/src") / path
                shutil.copyfile(projects["after"] / source, projects["before"] / source)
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
                    raw = probe(paths, suite, engine, name, args.profile, output)
                    result = compare(raw["before"], raw["after"], args.profile)
                    gc = {key: report["warm"][engine][name]["bytes"] for key, report in reports.items()}
                    rows.append(dict(suite=suite, engine=engine, operation=name, gc=gc, forks=raw, **result))
                    print(suite, engine, name, result["verdict"])
    for key, root in roots.items():
        verify_inputs(info[key], root)
    report = dict(revisions=info, java=java, platform=host, jvmArgs=JAVA[1:], profile=args.profile,
                  settings=BATCHES[args.profile], results=rows, classpaths=artifacts)
    (output / "measurements.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n")
    (output / "summary.md").write_text(summary(rows, args.profile))


if __name__ == "__main__":
    main()
