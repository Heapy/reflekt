"""Cross-check receiver and private-handle allocations with the same application JAR as JMH."""
import os
from pathlib import Path
from statistics import mean
import subprocess

from allocation_samples import BATCHES, parse_batches
from benchmark_forks import JAVA
from benchmark_inputs import CLASSPATH_PROTOCOL, fingerprint, resolved_jars

PROTOCOL = 7
SOURCES = Path(__file__).with_name("caller")


def batches(name, profile):
    total, warmup, samples = BATCHES[profile]
    if name.startswith("invokePair-"):
        _, size, workers = name.split("-")
        threads = int(workers)
        return threads, max(int(size), total // threads), warmup, samples
    return 1, total, warmup, samples


def allocation(text, expected, profile):
    header, *rows = text.splitlines()
    controls = batches(expected[3], profile)
    threads, count, _, samples = controls
    if header.split() != [*expected, *map(str, controls)] or len(rows) != threads:
        raise ValueError(f"Different caller trial or worker count for {expected}")
    counters = {}
    for row in rows:
        number, raw = row.split(maxsplit=1)
        worker = int(number)
        data = parse_batches(raw, samples)
        if worker <= 0 or worker in counters or data["operations"] != count:
            raise ValueError("Invalid worker identity or incomplete allocation trial")
        counters[worker] = mean(data["bytes"]) / count
    return mean(counters.values())


def settings(folder, suite, profile):
    files = [SOURCES / "CallerAllocation.java", SOURCES / suite / "CallerWork.java"]
    compiled = sorted(p for p in (folder / "caller").rglob("*") if p.is_file())
    if [p.relative_to(folder / "caller").as_posix() for p in compiled] != [
            "perf/CallerAllocation.class", "perf/CallerWork.class"]:
        raise ValueError("Unexpected caller driver inventory")
    return dict(jvmArgs=JAVA[1:], batches=list(BATCHES[profile]), driver=[fingerprint(p) for p in files + compiled])


def prepare(paths, folders, reports, suite, profile):
    for side, folder in folders.items():
        cp = paths[side]
        for engine, value in cp.items():
            if resolved_jars(value) != reports[side]["artifacts"][engine]["classpath"]:
                raise ValueError(f"JMH classpath changed for {side} {engine}")
        subprocess.run(["javac", "--release", "17", "-g:none", "-proc:none", "-classpath", cp["reflekt"],
                        "-d", folder / "caller", SOURCES / "CallerAllocation.java", SOURCES / suite / "CallerWork.java"],
                       check=True)
        reports[side]["caller"] = settings(folder, suite, profile)
    if reports["before"]["caller"] != reports["after"]["caller"]:
        raise ValueError("Different caller probes on the two revisions")


def header(data, side, engine, name, fork):
    jar = data["artifacts"][engine]["classpath"][0]
    return [data["runtimePair"], side, engine, name, str(fork), jar["sha256"]]


def measure(cp, folder, report, side, engine, name, fork, profile):
    expected = header(report, side, engine, name, fork)
    command = [*JAVA, "-cp", str(folder / "caller") + os.pathsep + cp, "perf.CallerWork",
               *expected[:-1], *map(str, batches(name, profile))]
    raw = subprocess.check_output(command, timeout=180, text=True)
    (folder / "forks" / str(fork) / f"{engine}-{name}.mx").write_text(raw)
    allocation(raw, expected, profile)


def read(folder, side, data, profile, engines, methods, forks):
    if (data.get("dirty") is not False or type(data.get("classpathProtocol")) is not int
            or data["classpathProtocol"] != CLASSPATH_PROTOCOL
            or data.get("caller") != settings(folder, data["suite"], profile)):
        raise ValueError("Unverified matrix caller inputs")
    pairs = {(e, n) for e in engines for n in methods}
    expected = {folder / "forks" / str(i) / f"{e}-{n}.{ext}"
                for e, n in pairs for i in range(forks) for ext in ("json", "mx")}
    if (set(data["artifacts"]) != set(engines)
            or {p for p in (folder / "forks").rglob("*") if p.is_file()} != expected):
        raise ValueError("Missing or unexpected matrix caller trials")
    return {(e, n): [allocation((folder / "forks" / str(i) / f"{e}-{n}.mx").read_text(),
                                header(data, side, e, n, i), profile) for i in range(forks)]
            for e, n in pairs}
