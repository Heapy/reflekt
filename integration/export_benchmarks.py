"""Refresh the public performance page from verified standard GitHub Actions runs."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile

from benchmark_scale import validate_standard
from benchmark import API, HANDLES, PROFILES, ROOT, fork_ci, fork_order, workload_for
from benchmark_forks import CLASSES, OPERATIONS, elapsed, merge_forks, nonnegative, reported_metrics, validate_entry

REPO = "Heapy/reflekt"
TARGET = ROOT / "docs" / "measurements.js"
ALL = set(API)


def download(run_id, suite, destination):
    run = json.loads(subprocess.check_output([
        "gh", "run", "view", str(run_id), "-R", REPO,
        "--json", "conclusion,headSha,createdAt,workflowName",
    ]))
    if run["conclusion"] != "success" or run["workflowName"] != "JVM performance":
        raise ValueError(f"Expected a successful JVM performance run, got {run}")
    artifact = "scale-standard" if suite == "scale" else f"jmh-{suite}-standard"
    subprocess.run(["gh", "run", "download", str(run_id), "-R", REPO, "-n", artifact, "-D", destination],
                   check=True)
    metadata = {"run": run_id, "date": run["createdAt"][:10], "revision": run["headSha"]}
    data = snapshot(destination, suite, metadata)
    if suite == "scale" and "scaleProtocol" not in data:
        raise ValueError("New publications require independent Gradle daemons for every scale size")
    return data


def snapshot(folder, suite, metadata):
    raw = json.loads((folder / "measurements.json").read_text())
    if raw.get("dirty", False):
        raise ValueError("A dirty checkout cannot be published")
    if raw["revision"] != metadata["revision"]:
        raise ValueError("Artifact revision differs from the workflow commit")
    cpu = re.search(r"^Model name:\s+(.+)$", (folder / "cpu.txt").read_text(), re.MULTILINE)
    info = {**metadata, "cpu": cpu[1].strip(), "platform": raw["platform"], "java": raw["java"].splitlines()[0]}
    for field in ("published", "classpathProtocol"):
        if field in raw:
            info[field] = raw[field]
    if suite == "scale":
        if "scaleProtocol" in raw:
            validate_standard(raw, folder)
            return {**info, **{k: raw[k] for k in ("scaleProtocol", "scaleRun", "classes", "engines", "warmups", "results")}}
        # Historic archives remain readable, but cannot be mistaken for a new verified run.
        if {"scaleRun", "classes", "engines", "warmups"}.intersection(raw):
            raise ValueError("Missing scale protocol")
        for count in ("1", "100", "500"):
            group = raw["results"][count]
            if set(group) != ALL | {"reflektNarrow"}:
                raise ValueError("Incomplete scale configurations")
            for case in group.values():
                if "warmup" in case or any("gradle" in s for phase in ("clean", "incremental") for s in case[phase]):
                    raise ValueError("Missing scale protocol")
                if len(case["cold"]) != 11 or any(len(case[k]) != 5 for k in ("clean", "incremental")):
                    raise ValueError("Only the standard scale profile can be published")
                for phase in ("clean", "incremental"):
                    for sample in case[phase]:
                        elapsed(sample, "kotlinMs")
                for sample in case["cold"]:
                    elapsed(sample)
        return {**info, "results": raw["results"]}

    if raw["profile"] != "standard" or tuple(raw["settings"]) != PROFILES["standard"]:
        raise ValueError("Only the standard JMH profile can be published")
    expected = ALL | {"handles"} if suite == "all" else ALL
    fresh = ALL | {f"handles.{name}" for name in HANDLES} if suite == "all" else ALL
    if (set(raw["warm"]) != expected or set(raw["cold"]) != fresh
            or any(len(raw["cold"][key]) != 21 for key in fresh)):
        raise ValueError("Incomplete warm or cold results")
    for samples in raw["cold"].values():
        for sample in samples:
            elapsed(sample)
    interleaved = "forkOrder" in raw or (folder / "forks").is_dir()
    if interleaved and (raw["suite"] != suite or raw.get("forkOrder") != fork_order(suite, "standard")):
        raise ValueError("Unexpected JMH launch order")
    for engine, measurements in raw["warm"].items():
        benchmarks = json.loads((folder / f"jmh-{engine}.json").read_text())
        workload = workload_for(engine, suite)
        keys = [b["benchmark"].split(".")[-1] for b in benchmarks]
        if set(keys) != OPERATIONS[workload] or len(keys) != len(set(keys)) or set(measurements) != set(keys):
            raise ValueError(f"Unexpected operations for {suite} on {engine}")
        for benchmark in benchmarks:
            key = benchmark["benchmark"].split(".")[-1]
            method = f"{CLASSES[workload]}.{key}"
            if interleaved:
                metric, allocated = validate_entry(benchmark, method, PROFILES["standard"])
                original = merge_forks(folder, engine, key, method, PROFILES["standard"])
                if original != benchmark or measurements[key].get("forkCI95") != fork_ci(metric["rawData"]):
                    raise ValueError(f"Combined data differs from raw forks for {method}")
            else:
                metric, allocated = reported_metrics(benchmark, method, PROFILES["standard"])
            row = measurements[key]
            if (not nonnegative(row.get("ns")) or not nonnegative(row.get("bytes"))
                    or row["ns"] != metric["score"] or row["bytes"] != allocated["score"]
                    or row["error"] != metric["scoreError"]):
                raise ValueError(f"Unexpected JMH score for {key}")
            samples = metric["rawData"]
            # A fork is the independent unit. The six iterations share one JVM and JIT profile.
            measurements[key]["forkCI95"] = fork_ci(samples)
            measurements[key]["samples"] = samples
    return {**info, "warm": raw["warm"], "cold": raw["cold"], "artifacts": raw["artifacts"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", type=int, required=True, help="Single comparison run for every workload")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        data = {key: download(args.run, "all" if key == "api" else key, Path(directory) / key)
                for key in ("api", "dispatch", "scale")}
    if len({(d["cpu"], d["platform"], d["java"], d["revision"]) for d in data.values()}) != 1:
        raise ValueError("Comparison artifacts must use the same host configuration and revision")
    if len({json.dumps(d.get("published"), sort_keys=True) for d in data.values()}) != 1:
        raise ValueError("The published binaries changed between workloads")
    if len({d.get("classpathProtocol") for d in data.values()}) != 1:
        raise ValueError("The runtime classpath protocol changed between workloads")
    values = json.dumps(data, separators=(",", ":"), allow_nan=False)
    TARGET.write_text("const measurements = " + values + "\n")


if __name__ == "__main__":
    main()
