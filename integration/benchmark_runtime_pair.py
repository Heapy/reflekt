"""Interleave baseline and candidate processes for each cold start and each JMH method."""
import argparse
from contextlib import ExitStack
import json
from math import isfinite
from pathlib import Path
import platform
import random
from statistics import mean
import subprocess
from uuid import uuid4

from benchmark import API, JAVA, PROFILES, endpoints, first_use, prepare_api, run_jmh
from benchmark_inputs import ROOT, consumer, inputs, verify_inputs
from benchmark_workload import dependencies, require_same, workload
from export_benchmarks import OPERATIONS

SIDES = ("before", "after")
CLASSES = {"api": "perf.ApiCalls", "dispatch": "perf.DispatchCalls"}


def schedule(suite, profile):
    """Shuffle conditions inside rounds but alternate which side runs first for each condition."""
    rng = random.Random(42)
    forks, _, _, _, starts = PROFILES[profile]

    def rounds(names, count):
        cases = list(enumerate(names))
        for i in range(count):
            # Keep each unchanged control near its target, with the same revision order.
            order = []
            rng.shuffle(cases)
            for j, name in cases:
                for engine in rng.sample(API, len(API)):
                    order.append([engine, name, SIDES[(i + j) % 2]])
            yield order
    return dict(cold=list(rounds(["firstUse"], starts)), warm=list(rounds(sorted(OPERATIONS[suite]), forks)))


def prepare(projects, folders, suite):
    if suite == "dispatch":
        for project in projects.values():
            endpoints(project)
    work = require_same({key: workload(project, suite) for key, project in projects.items()})
    paths, artifacts = {key: {} for key in projects}, {key: {} for key in projects}
    for key, project in projects.items():
        folders[key].mkdir(parents=True, exist_ok=True)
        for engine in API:
            paths[key][engine], artifacts[key][engine] = prepare_api(
                project, engine, dispatch=suite == "dispatch", output=folders[key], allow_legacy=key == "before")
    for engine in API:
        require_same({key: dependencies(work, data[engine]["jars"]) for key, data in artifacts.items()})
    return work, paths, artifacts


def validate_entry(entry, benchmark, settings):
    forks, warmups, iterations, duration, _ = settings
    duration = duration.replace("ms", " ms") if duration.endswith("ms") else duration.replace("s", " s")
    expected = dict(benchmark=benchmark, jmhVersion="1.37", mode="avgt", forks=forks, threads=1, jvmArgs=JAVA[1:],
                    warmupIterations=warmups, measurementIterations=iterations, warmupBatchSize=1, measurementBatchSize=1,
                    warmupTime=duration, measurementTime=duration)
    if any(entry.get(k) != v for k, v in expected.items()):
        raise ValueError(f"Unexpected JMH settings in {benchmark}")
    for metric, unit in ((entry["primaryMetric"], "ns/op"), (entry["secondaryMetrics"]["gc.alloc.rate.norm"], "B/op")):
        data = metric["rawData"]
        if (metric["scoreUnit"] != unit or len(data) != forks or any(len(fork) != iterations for fork in data)
                or any(not isfinite(value) or value < 0 for fork in data for value in fork)):
            raise ValueError(f"Unexpected {unit} samples in {benchmark}")


def aggregate(folder, engine, suite, name, profile):
    """Keep the original JMH files intact. Combine only raw samples and their arithmetic means."""
    settings = PROFILES[profile]
    benchmark = f"{CLASSES[suite]}.{name}"
    entries = []
    for i in range(settings[0]):
        entry, = json.loads((folder / "forks" / str(i) / f"{engine}-{name}.json").read_text())
        validate_entry(entry, benchmark, (1, *settings[1:]))
        entries.append(entry)
    headers = [{k: v for k, v in entry.items() if k not in ("primaryMetric", "secondaryMetrics")} for entry in entries]
    if any(header != headers[0] for header in headers):
        raise ValueError(f"Different fork settings in {benchmark}")

    def combine(metrics):
        samples = [metric["rawData"][0] for metric in metrics]
        # JMH did not compute a joint error estimate across these separate single-fork launches.
        return dict(rawData=samples, scoreUnit=metrics[0]["scoreUnit"], score=mean(map(mean, samples)), scoreError=None)

    result = dict(headers[0], forks=settings[0])
    result["primaryMetric"] = combine([entry["primaryMetric"] for entry in entries])
    key = "gc.alloc.rate.norm"
    result["secondaryMetrics"] = {key: combine([entry["secondaryMetrics"][key] for entry in entries])}
    return result


def write(target, data):
    target.write_text(json.dumps(data, indent=2, allow_nan=False) + "\n")


def collect(paths, folders, reports, suite, profile, audit):
    plan = schedule(suite, profile)
    settings = (1, *PROFILES[profile][1:])
    for report in reports.values():
        report.update(runtimePair=audit, schedule=plan, cold={engine: [] for engine in API}, warm={})
    for phase, rounds in plan.items():
        for i, current in enumerate(rounds):
            for engine, name, first in current:
                for key in (SIDES if first == "before" else reversed(SIDES)):
                    cp = paths[key][engine]
                    if phase == "cold":
                        main = "perf.FirstUse" if suite == "api" else CLASSES[suite]
                        reports[key]["cold"][engine].append(first_use(cp, main))
                    else:
                        destination = folders[key] / "forks" / str(i)
                        destination.mkdir(parents=True, exist_ok=True)
                        benchmark = f"{CLASSES[suite]}.{name}"
                        entry, = run_jmh(cp, benchmark, destination / f"{engine}-{name}.json", settings)
                        validate_entry(entry, benchmark, settings)
    for key, folder in folders.items():
        for engine in API:
            combined = {name: aggregate(folder, engine, suite, name, profile) for name in sorted(OPERATIONS[suite])}
            write(folder / f"jmh-{engine}.json", list(combined.values()))
            reports[key]["warm"][engine] = {
                name: dict(ns=data["primaryMetric"]["score"], error=None,
                           bytes=data["secondaryMetrics"]["gc.alloc.rate.norm"]["score"])
                for name, data in combined.items()}
        write(folder / "measurements.json", reports[key])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    args = parser.parse_args()
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    info = {key: inputs(root) for key, root in roots.items()}
    if any(identity["dirty"] for identity in info.values()):
        raise ValueError("A paired runtime audit requires clean checkouts")
    env = dict(java=subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
               platform=f"{platform.system()} {platform.machine()}", profile=args.profile, settings=PROFILES[args.profile])
    audit = uuid4().hex
    with ExitStack() as stack:
        prepared = {}
        for suite in CLASSES:
            folders = {key: args.output.resolve() / key / suite for key in roots}
            projects = {key: stack.enter_context(consumer("jmh-pair-", root)) for key, root in roots.items()}
            work, paths, artifacts = prepare(projects, folders, suite)
            reports = {key: dict(**info[key], **env, suite=suite, workload=work, artifacts=artifacts[key])
                       for key in roots}
            prepared[suite] = paths, folders, reports
        for suite, arguments in prepared.items():
            for key, root in roots.items():
                verify_inputs(info[key], root)
            collect(*arguments, suite, args.profile, audit)
    for key, root in roots.items():
        verify_inputs(info[key], root)


if __name__ == "__main__":
    main()
