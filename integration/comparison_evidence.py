"""Recompute a standard all or dispatch comparison from the original JVM observations."""
import argparse
from pathlib import Path
import re

from benchmark import (API, OPERATIONS, PROFILES, check_call_sites, check_dependencies, cold_mains, cold_order,
                       combined_results, comparison_inputs, first_use_sample, fork_order, render_summary)
from benchmark_forks import elapsed, nonnegative, reported_metrics
from benchmark_inputs import ROOT, check_input, fingerprint, raw_json, same, verified_sizes
from benchmark_workload import compiler, dependencies

STANDARD = PROFILES["standard"]


def check_classpaths(folder, report, legacy, files):
    dispatch = report["suite"] == "dispatch"
    if set(report["artifacts"]) != set(API) or ("build" in report) != (report["suite"] == "all"):
        raise ValueError("Incomplete comparison workloads")
    work = dict(kotlin=compiler((ROOT / "integration/settings.gradle.kts").read_bytes()))
    paths, shared = {}, {}
    for engine in API:
        artifact = report["artifacts"][engine]
        if set(artifact) != {"classpath", "jars", "indexCompressedBytes"}:
            raise ValueError(f"Unexpected comparison artifact for {engine}")
        dependencies(work, artifact, report)
        entries = paths[engine] = artifact["classpath"]
        jars = artifact["jars"]
        check_dependencies(engine, jars)
        size = artifact["indexCompressedBytes"]
        if (type(size) is not int or not 0 <= size < entries[0]["bytes"]
                or (size > 0) != engine.startswith("reflekt") or list(jars) != [e["name"] for e in entries]
                or [name for name in jars if name.startswith("jmh-core-")] != ["jmh-core-1.37.jar"]
                or any(entry["bytes"] <= 0 for entry in entries)):
            raise ValueError(f"Wrong index or runtime classpath for {engine}")
        for entry in entries[1:]:
            same(entry, shared.setdefault(entry["name"], entry), "shared JVM dependency")
        path = folder / f"{engine}.bytecode.txt"
        files.add(path)
        code = path.read_text()
        workload = "Route" if dispatch else "Workload"
        if ("class perf.ApiKt " not in code or f"class perf.{workload} " not in code
                or ("getLiteKClass:" in code) != (engine == "lite")):
            raise ValueError(f"Wrong adapter or workload in {path}")
        check_call_sites(engine, dispatch, None, code)
    if not dispatch:
        build = report["build"]
        entries = paths["handles"] = build["runtimeJars"]
        sizes = verified_sizes(entries, report["published"])
        dsl, = (name for name in sizes if name.startswith("reflekt-dsl-"))
        if (set(sizes) != {*shared, dsl} or type(build["jarBytes"]) is not int or build["jarBytes"] <= 0
                or any(not nonnegative(build[k]) or not build[k] for k in ("cleanSeconds", "incrementalSeconds"))):
            raise ValueError("Invalid handles workload or build inputs")
        for entry in entries:
            if entry["name"] != dsl:
                same(entry, shared[entry["name"]], "handles dependency")
        if not legacy:
            path = folder / "handles.bytecode.txt"
            files.add(path)
            code = path.read_text()
            if ("class perf.Construct " not in code or "class perf.Cold " not in code
                    or any(f"perf.Target {op}()" not in code for op in OPERATIONS["handles"])):
                raise ValueError("Missing constructor workloads in handles bytecode")
    return paths


def check_cold(report, observations):
    cases = cold_mains(report["suite"])
    repeat = STANDARD[-1]
    if set(report["cold"]) != set(cases) or any(len(group) != repeat for group in report["cold"].values()):
        raise ValueError("Incomplete fresh JVM results")
    for group in report["cold"].values():
        for sample in group:
            elapsed(sample)
    if observations is None:
        return
    results = {case: [] for case in cases}
    last = 0
    for case, row in zip(cold_order(cases, repeat), observations["cold"], strict=True):
        start, end = row["startNs"], row["endNs"]
        if (case != row["case"] or row["main"] != list(cases[case])
                or type(start) is not int or type(end) is not int or not last <= start < end
                or not re.fullmatch(r"[1-9][0-9]*\n", row["stdout"])):
            raise ValueError(f"Invalid fresh JVM observation for {case}")
        results[case].append(first_use_sample(start, end, row["stdout"]))
        last = end
    same(report["cold"], results, "fresh JVM samples")


def check_forks(folder, report, files):
    suite = report["suite"]
    plan = fork_order(suite, "standard")
    same(report["forkOrder"], plan, "JMH launch order")
    jvm = None
    for i, group in enumerate(plan):
        for engine, method in group:
            path = folder / "forks" / str(i) / f"{engine}-{method.split('.')[-1]}.json"
            files.add(path)
            entry, = raw_json(path)
            reported_metrics(entry, method, (1, *STANDARD[1:]))
            identity = tuple(entry[field] for field in ("jvm", "jdkVersion", "vmName", "vmVersion"))
            binary, version, name, build = identity
            if ("params" in entry or jvm not in (None, identity) or not Path(binary).is_absolute()
                    or not binary.endswith("/bin/java") or not version.startswith("17.")
                    or f'version "{version}"' not in report["java"].splitlines()[0]
                    or not name or name not in report["java"] or f"(build {build}," not in report["java"]):
                raise ValueError(f"Wrong JVM or unexpected benchmark parameters in {path}")
            jvm = identity
    warm, samples = {}, {}
    for engine in (*API, "handles") if suite == "all" else API:
        path = folder / f"jmh-{engine}.json"
        files.add(path)
        combined, warm[engine] = combined_results(folder, engine, suite, "standard")
        same(raw_json(path), combined, f"combined {engine} measurements")
        samples[engine] = {entry["benchmark"].split(".")[-1]: entry["primaryMetric"]["rawData"] for entry in combined}
    same(report["warm"], warm, "warm results")
    return samples


def inspect(folder, after, suite, legacy):
    if suite not in ("all", "dispatch") or type(legacy) is not bool:
        raise ValueError("Expected a complete all or dispatch comparison")
    if folder.is_symlink() or any(p.is_symlink() for p in folder.rglob("*")):
        raise ValueError("Unexpected symlink in comparison archive")
    report = raw_json(folder / "measurements.json")
    check_input(report, "after", after)
    same((report["suite"], report["profile"], report["settings"]), (suite, "standard", STANDARD), "JMH settings")
    cpu = folder / "cpu.txt"
    if not re.search(r"^Model name:[ \t]+\S", cpu.read_text(), re.M) or not report["platform"].strip():
        raise ValueError("Missing comparison machine identity")
    files = {folder / "measurements.json", folder / "summary.md", cpu}
    paths = check_classpaths(folder, report, legacy, files)
    samples = check_forks(folder, report, files)
    observations = None
    if legacy:
        if "observations" in report:
            raise ValueError("Legacy replay cannot skip recorded observations")
    else:
        path = folder / "observations.json"
        files.add(path)
        same(report["observations"], fingerprint(path), "comparison observations")
        observations = raw_json(path)
        same(observations["inputs"], comparison_inputs(folder, report, paths), "original comparison inputs")
    check_cold(report, observations)
    if files != {path for path in folder.rglob("*") if path.is_file()}:
        raise ValueError("Missing or unexpected comparison artifact")
    if (folder / "summary.md").read_bytes() != render_summary(report).encode():
        raise ValueError("Comparison summary differs from original data")
    return report, samples


def replay_with_samples(folder, after, suite, *, legacy=False):
    """The public export uses the checked fork observations directly."""
    try:
        return inspect(folder, after, suite, legacy)
    except (OSError, KeyError, TypeError, IndexError, AttributeError, RuntimeError, OverflowError) as error:
        raise ValueError(f"Invalid standard {suite} comparison in {folder}: {error}") from error


def replay(folder: Path, after: str, suite: str, *, legacy: bool = False) -> dict:
    """Legacy archives retain per-process milliseconds, without original JVM output or launch timestamps."""
    return replay_with_samples(folder, after, suite, legacy=legacy)[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--replay", type=Path, required=True)
    parser.add_argument("--after", required=True, help="Expected complete commit ID")
    parser.add_argument("--suite", choices=["all", "dispatch"], required=True)
    parser.add_argument("--legacy", action="store_true", help="Replay archives without original cold JVM output")
    args = parser.parse_args()
    try:
        report = replay(args.replay, args.after, args.suite, legacy=args.legacy)
    except ValueError as error:
        parser.error(str(error))
    print(f"Verified {sum(map(len, report['warm'].values()))} warm cases and "
          f"{sum(map(len, report['cold'].values()))} fresh JVM samples at {args.after}")
    if args.legacy:
        print("Legacy archive has no original cold JVM output, launch timestamps or handles bytecode.")


if __name__ == "__main__":
    main()
