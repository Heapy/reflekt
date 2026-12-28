"""Verifiable JMH settings and raw samples shared by the comparison and paired workflows."""
import json
from statistics import mean
from sys import float_info

JAVA = ["java", "-Xms256m", "-Xmx256m", "-XX:+UseG1GC"]
CLASSES = {"api": "perf.ApiCalls", "dispatch": "perf.DispatchCalls", "handles": "perf.Construct"}
OPERATIONS = {
    "api": {"invoke", "invokeDefault", "findAndInvoke", "read", "metadata", "construct", "findAndConstruct"},
    "dispatch": {"direct", "invoke", "invokeDefault", "findAndInvoke", "read"},
    "handles": {"adapter", "direct", "indexedLite", "javaReflection", "kotlinReflection", "reflectLite", "typed"},
}


def nonnegative(value):
    # JSON booleans compare equal to 0 and 1. Samples must also fit a finite JVM double.
    return type(value) in (float, int) and 0 <= value <= float_info.max


def elapsed(sample, key="firstUseMs"):
    label = "fresh JVM" if key == "firstUseMs" else "compilation"
    if not isinstance(sample, dict):
        raise ValueError(f"Malformed {label} timing")
    duration, wall = sample.get(key), sample.get("wallMs")
    if not nonnegative(duration) or not nonnegative(wall) or not 0 < duration <= wall:
        raise ValueError(f"Invalid {label} timing: {key}={duration!r}, wallMs={wall!r}")
    return duration, wall


def validate_entry(entry, benchmark, settings, *, threads=1, count=None):
    forks, warmups, iterations, duration, _ = settings
    duration = duration.replace("ms", " ms") if duration.endswith("ms") else duration.replace("s", " s")
    expected = dict(benchmark=benchmark, jmhVersion="1.37", mode="avgt", forks=forks, threads=threads, jvmArgs=JAVA[1:],
                    warmupIterations=warmups, measurementIterations=iterations, warmupBatchSize=1, measurementBatchSize=1,
                    warmupTime=duration, measurementTime=duration)
    if count is not None:
        expected["params"] = {"count": str(count)}
    if not isinstance(entry, dict) or any(
            type(entry.get(k)) is not type(v) or entry[k] != v for k, v in expected.items()):
        raise ValueError(f"Unexpected JMH settings in {benchmark}")
    try:
        metrics = entry["primaryMetric"], entry["secondaryMetrics"]["gc.alloc.rate.norm"]
    except (KeyError, TypeError) as error:
        raise ValueError(f"Missing timing or GC data in {benchmark}") from error
    for metric, unit in zip(metrics, ("ns/op", "B/op")):
        data = metric.get("rawData") if isinstance(metric, dict) else None
        if (not isinstance(data, list) or metric.get("scoreUnit") != unit or len(data) != forks
                or any(not isinstance(fork, list) or len(fork) != iterations for fork in data)
                or any(not nonnegative(x) or (unit == "ns/op" and x == 0) for fork in data for x in fork)):
            raise ValueError(f"Unexpected {unit} samples in {benchmark}")
    return metrics


def reported_metrics(entry, benchmark, settings, **case):
    """Check scores produced by JMH itself, before combining independently launched forks."""
    metrics = validate_entry(entry, benchmark, settings, **case)
    for metric in metrics:
        # JMH 1.37 adds iterations in order. Python's sum() can use compensated summation.
        total = 0.0
        for fork in metric["rawData"]:
            for value in fork:
                total += value
        score = metric.get("score")
        if not nonnegative(score) or score != total / (settings[0] * settings[2]):
            raise ValueError(f"Inconsistent {metric['scoreUnit']} score in {benchmark}")
    return metrics


def merge_forks(folder, engine, name, benchmark, settings, **case):
    """Keep the original JMH files intact. Combine only raw samples and their arithmetic means."""
    entries = []
    for i in range(settings[0]):
        entry, = json.loads((folder / "forks" / str(i) / f"{engine}-{name}.json").read_text())
        validate_entry(entry, benchmark, (1, *settings[1:]), **case)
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
