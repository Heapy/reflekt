"""Read-only cross-check of zero-caller JMH allocation misses in a paired standard archive."""
import argparse
import json
from pathlib import Path
from statistics import mean

from benchmark_forks import nonnegative
from benchmark_runtime_pair import CACHE_SHARDS, SELECTIONS, SIDES, paired_settings
from benchmark_typed import SUITE as TYPED
from compare_budgets import measured, paired_interval, read_run, report

SCOPES = {"handles", TYPED, *CACHE_SHARDS}


def profiler_rate(metric, iterations):
    samples = metric.get("rawData") if isinstance(metric, dict) else None
    if (not isinstance(samples, list) or len(samples) != 1 or not isinstance(samples[0], list)
            or len(samples[0]) != iterations or metric.get("scoreUnit") != "MB/sec"
            or not nonnegative(metric.get("score")) or not all(map(nonnegative, samples[0]))):
        raise ValueError("Invalid or missing single-fork gc.alloc.rate samples")
    # JMH 1.37 GCProfiler divides by 1024 twice. Its reported score sums iterations in order.
    total = 0.0
    for value in samples[0]:
        total += value
    rate = metric["score"] * 1024**2
    if metric["score"] != total / iterations or not nonnegative(rate):
        raise ValueError("Inconsistent gc.alloc.rate score")
    return rate


def movement(deltas):
    return dict(change=mean(deltas), change95=paired_interval(deltas))


def contrast(before, after):
    changes = [y - x for x, y in zip(before, after, strict=True)]
    return dict(before=mean(before), after=mean(after), **movement(changes))


def evidence(folder, suite, runs, rows, iterations):
    labels = {f"{suite} · {e} {n}": (e, n) for e, n in runs[0]["caller"]}
    controls = {r["metric"]: r["controls"][0]["metric"] for r in rows if r["unit"] == "ns/op"}

    def rates(label):
        engine, name = labels[label]
        result = []
        for side, run in zip(SIDES, runs, strict=True):
            forks = folder / side / suite / "forks"
            samples = []
            for i in range(len(run["caller"][engine, name])):
                entry, = measured(forks / str(i) / f"{engine}-{name}.json")
                samples.append(profiler_rate(entry["secondaryMetrics"].get("gc.alloc.rate"), iterations))
            result.append(samples)
        return result

    diagnostics, other = {}, []
    for row in rows:
        if row.get("source") != "JMH GC" or row["verdict"] != "missed":
            continue
        label = row["metric"]
        # The existing gate selects paired single-worker cases with zero in every caller trial.
        if "rate" not in row:
            other.append(label)
            continue
        engine, name = labels[label]
        times, sizes = zip(*(run[suite][engine][0][name] for run in runs), strict=True)
        item = diagnostics[label] = dict(
            pairs=len(times[0]), timeNs=contrast(*times), gcBop=contrast(*sizes),
            callerBop=contrast(*(run["caller"][engine, name] for run in runs)),
            estimatedBps=row["rate"], profilerBps=contrast(*rates(label)),
        )
        control = controls[label]
        if all(value == 0 for run in runs for value in run["caller"][labels[control]]):
            reference = rates(control)
            # A different JVM runs the matched control. Illustrate the scale using its baseline rate only.
            scale = [rate * (y - x) / 1e9 for rate, x, y in zip(reference[0], *times, strict=True)]
            item["control"] = dict(metric=control, profilerBps=contrast(*reference),
                                   constantRateScaleBop=movement(scale))
    return dict(diagnostics=diagnostics, otherGcMisses=other)


def diagnose(folder, before, after, scope):
    if scope not in SCOPES:
        raise ValueError("Expected a paired standard archive with per-fork caller trials")
    suite, = SELECTIONS[scope]
    runs = [read_run(folder / side, revision, "standard", selection=scope)
            for side, revision in zip(SIDES, (before, after), strict=True)]
    rows = report(*runs, "standard", selection=scope)
    if not all(run.get("runtimePair") and run.get("caller") for run in runs):
        raise ValueError("Missing paired caller trials")
    base = runs[0]
    iterations = paired_settings("standard", scope, suite, base["startupProtocol"])[2]
    return dict(scope=scope, before=before, after=after, runtimePair=base["runtimePair"],
                platform=base["platform"], jvm=base["jmhJvm"], iterationsPerFork=iterations,
                method="Paired fork changes, 95% t intervals. Profiler B/s and GC B/op share the byte counter. "
                       "The control scale uses its baseline B/s times the target latency change. "
                       "These observations cannot identify the allocating thread or waive a budget.",
                **evidence(folder, suite, runs, rows, iterations))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--scope", required=True, choices=sorted(SCOPES))
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    args = parser.parse_args()
    print(json.dumps(diagnose(args.folder, args.before, args.after, args.scope), indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
