"""Refresh the public performance page from verified standard GitHub Actions runs."""
import argparse
import json
from math import sqrt
from statistics import mean, stdev
from pathlib import Path
import re
import subprocess
import tempfile

from benchmark import API, HANDLES, JAVA, PROFILES, ROOT

REPO = "Heapy/reflekt"
TARGET = ROOT / "docs" / "measurements.js"
ALL = set(API)
OPERATIONS = {
    "api": {"invoke", "invokeDefault", "findAndInvoke", "read", "metadata", "construct", "findAndConstruct"},
    "dispatch": {"direct", "invoke", "invokeDefault", "findAndInvoke", "read"},
    "handles": {"adapter", "direct", "indexedLite", "javaReflection", "kotlinReflection", "reflectLite", "typed"},
}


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
    return snapshot(destination, suite, metadata)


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
        for count in ("1", "100", "500"):
            group = raw["results"][count]
            if set(group) != ALL | {"reflektNarrow"}:
                raise ValueError("Incomplete scale configurations")
            for case in group.values():
                if len(case["cold"]) != 11 or any(len(case[k]) != 5 for k in ("clean", "incremental")):
                    raise ValueError("Only the standard scale profile can be published")
        return {**info, "results": raw["results"]}

    if raw["profile"] != "standard" or tuple(raw["settings"]) != PROFILES["standard"]:
        raise ValueError("Only the standard JMH profile can be published")
    expected = ALL | {"handles"} if suite == "all" else ALL
    fresh = ALL | {f"handles.{name}" for name in HANDLES} if suite == "all" else ALL
    if (set(raw["warm"]) != expected or set(raw["cold"]) != fresh
            or any(len(raw["cold"][key]) != 21 for key in fresh)):
        raise ValueError("Incomplete warm or cold results")
    for engine, measurements in raw["warm"].items():
        benchmarks = json.loads((folder / f"jmh-{engine}.json").read_text())
        workload = "handles" if engine == "handles" else "dispatch" if suite == "dispatch" else "api"
        keys = [b["benchmark"].split(".")[-1] for b in benchmarks]
        if set(keys) != OPERATIONS[workload] or len(keys) != len(set(keys)) or set(measurements) != set(keys):
            raise ValueError(f"Unexpected operations for {suite} on {engine}")
        for benchmark in benchmarks:
            metric = benchmark["primaryMetric"]
            samples = metric["rawData"]
            key = benchmark["benchmark"].split(".")[-1]
            if (metric["scoreUnit"] != "ns/op" or len(samples) != 3 or any(len(fork) != 6 for fork in samples)
                    or metric["score"] != measurements[key]["ns"] or benchmark["threads"] != 1
                    or metric["scoreError"] != measurements[key]["error"]
                    or benchmark["secondaryMetrics"]["gc.alloc.rate.norm"]["score"] != measurements[key]["bytes"]
                    or benchmark["warmupIterations"] != 4 or benchmark["warmupTime"] != "1 s"
                    or benchmark["measurementTime"] != "1 s" or benchmark["mode"] != "avgt"
                    or benchmark["jvmArgs"] != JAVA[1:] or benchmark["jmhVersion"] != "1.37"):
                raise ValueError(f"Unexpected JMH settings or score for {key}")
            # A fork is the independent unit. The six iterations share one JVM and JIT profile.
            fork_means = [mean(fork) for fork in samples]
            measurements[key]["forkCI95"] = 4.302652729911275 * stdev(fork_means) / sqrt(3)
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
