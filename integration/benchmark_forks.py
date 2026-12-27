"""Verifiable JMH settings and raw samples shared by the comparison and paired workflows."""
import json
from math import isfinite
from statistics import mean

JAVA = ["java", "-Xms256m", "-Xmx256m", "-XX:+UseG1GC"]
CLASSES = {"api": "perf.ApiCalls", "dispatch": "perf.DispatchCalls", "handles": "perf.Construct"}
OPERATIONS = {
    "api": {"invoke", "invokeDefault", "findAndInvoke", "read", "metadata", "construct", "findAndConstruct"},
    "dispatch": {"direct", "invoke", "invokeDefault", "findAndInvoke", "read"},
    "handles": {"adapter", "direct", "indexedLite", "javaReflection", "kotlinReflection", "reflectLite", "typed"},
}


def validate_entry(entry, benchmark, settings, *, threads=1, count=None):
    forks, warmups, iterations, duration, _ = settings
    duration = duration.replace("ms", " ms") if duration.endswith("ms") else duration.replace("s", " s")
    expected = dict(benchmark=benchmark, jmhVersion="1.37", mode="avgt", forks=forks, threads=threads, jvmArgs=JAVA[1:],
                    warmupIterations=warmups, measurementIterations=iterations, warmupBatchSize=1, measurementBatchSize=1,
                    warmupTime=duration, measurementTime=duration)
    if count is not None:
        expected["params"] = {"count": str(count)}
    if any(entry.get(k) != v for k, v in expected.items()):
        raise ValueError(f"Unexpected JMH settings in {benchmark}")
    for metric, unit in ((entry["primaryMetric"], "ns/op"), (entry["secondaryMetrics"]["gc.alloc.rate.norm"], "B/op")):
        data = metric["rawData"]
        if (metric["scoreUnit"] != unit or len(data) != forks or any(len(fork) != iterations for fork in data)
                or any(not isfinite(value) or value < 0 for fork in data for value in fork)):
            raise ValueError(f"Unexpected {unit} samples in {benchmark}")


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
