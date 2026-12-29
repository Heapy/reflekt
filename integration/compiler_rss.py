"""Validate the sampler clock, task boundaries and independent Gradle and Kotlin RSS peaks."""

PROTOCOL = 1
SAMPLE_PAUSE_MS = 10
# Linux reads /proc directly. Darwin spawns ps for each PID and coalesces background timers.
MAX_GAP_MS = {"Linux": 50, "Darwin": 125}
SOURCE = {"Linux": "/proc/<pid>/status VmRSS", "Darwin": "ps -o rss="}


def positive(value):
    return type(value) is int and value > 0


def peak(record, pid, system, *, legacy=False, gradle=None, clean=False):
    if legacy:
        if not isinstance(record, list) or len(record) < 2 or not all(map(positive, record)):
            raise ValueError("Missing or invalid legacy RSS samples")
        return dict(peakRssBytes=max(record), sampleCount=len(record))

    fields = {"pid", "releasedNs", "completedNs", "samples"}
    if gradle is not None:
        fields.add("firstPoll")
    if (not isinstance(system, str) or system not in MAX_GAP_MS or not isinstance(record, dict)
            or set(record) != fields
            or not positive(record["pid"]) or record["pid"] != pid or not isinstance(record["samples"], list)):
        raise ValueError("Missing or invalid timed RSS observations")
    release, complete = record["releasedNs"], record["completedNs"]
    rows = record["samples"]
    if not positive(release) or not positive(complete) or release >= complete:
        raise ValueError("Invalid RSS task boundaries")

    # During a clean compile Kotlin starts inside the task. Its first visible poll starts a
    # contiguous suffix of the Gradle polls. An incremental compile must reuse it throughout.
    offset = record.get("firstPoll", 0)
    if gradle is not None:
        parent = gradle["samples"]
        if (type(offset) is not int or offset < 0 or bool(offset) != clean or offset + len(rows) != len(parent)
                or release != gradle["releasedNs"] or complete != gradle["completedNs"]):
            raise ValueError("Kotlin RSS observations do not cover the expected Gradle polls")
    if len(rows) < 3 or any(not isinstance(row, dict) or set(row) != {"atNs", "bytes"}
                                or not positive(row["atNs"]) or not positive(row["bytes"]) for row in rows):
        raise ValueError("Incomplete or invalid RSS samples")
    times = [row["atNs"] for row in rows]
    starts = release <= times[0] if offset else times[0] <= release <= times[1]
    if not starts or not times[-2] <= complete <= times[-1]:
        raise ValueError("RSS samples do not bracket the task")
    if gradle is not None:
        for i, t in enumerate(times, offset):
            if t <= parent[i]["atNs"] or (i + 1 < len(parent) and t >= parent[i + 1]["atNs"]):
                raise ValueError("Kotlin RSS observations are out of step with Gradle")
    gaps = [b - a for a, b in zip(times, times[1:])]
    if min(gaps) <= 0 or max(gaps) > MAX_GAP_MS[system] * 1_000_000:
        raise ValueError(f"Invalid RSS sampling interval in ns: {min(gaps)} to {max(gaps)} on {system}")

    # A plateau is still current at its last observation.
    size, when = max((row["bytes"], row["atNs"]) for row in rows)
    return dict(peakRssBytes=size, sampleCount=len(rows), peakAgeNs=times[-1] - when,
                firstSampleNs=times[0], lastSampleNs=times[-1], maxGapNs=max(gaps))
