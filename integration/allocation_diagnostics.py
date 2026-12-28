"""Replay untimed HotSpot diagnostics with python3 integration/allocation_diagnostics.py results/allocations."""
import argparse
from collections import Counter
import hashlib
from itertools import product
import json
from pathlib import Path
import re
from urllib.parse import unquote

from allocation_samples import BATCHES, parse_batches
from benchmark_inputs import fingerprint


SITES = {"api": "perf.Workload", "dispatch": "perf.Route"}
ENGINES = ("reflekt", "reflektLite")
ACTIONS = ("read", "invoke", "invokeDefault", "findAndInvoke")
BOUNDARY = "perf.AllocationTargets$Completed"
LOG = "jit+compilation=debug,jit+inlining=debug,gc=info,gc+heap+exit=info,class+load=info"


def cases():
    return product(("before", "after"), SITES, ENGINES, ACTIONS)


def identity(record, side, suite, engine, operation):
    jars = record["classpaths"][suite][engine][side]
    digest = hashlib.sha256(json.dumps(jars, sort_keys=True).encode()).hexdigest()
    return "-".join((side, suite, engine, operation, record["revisions"][side]["revision"], digest))


def targets(path, tag, suite):
    raw = path.read_text().splitlines()
    count, _, batches = BATCHES["standard"]
    if len(raw) < 3 or parse_batches(raw[0], batches)["operations"] != count:
        raise ValueError(f"Incomplete diagnostic process {path}")
    pid, actual = raw[1].split()
    if not pid.isdecimal() or actual != tag:
        raise ValueError(f"Different diagnostic inputs {path}")
    rows = [line.split() for line in raw[2:]]
    if any(len(row) != 3 for row in rows):
        raise ValueError(f"Invalid target inventory {path}")
    receivers, handles, bodies = zip(*rows)
    expected = [f"perf.Handler{i}" for i in range(32)] if suite == "dispatch" else ["perf.Sample"]
    if (list(receivers) != expected or len(set(bodies)) != len(expected)
            or any(not name.startswith("perf.ReflektIndex_") for name in bodies)):
        raise ValueError(f"Different receiver or body classes {path}")
    return pid, receivers, set(handles), set(bodies)


def inspect(folder, record, side, suite, engine, operation):
    label = "-".join((side, suite, engine, operation))
    log, output = (folder / (label + ext) for ext in (".inlining.log", ".targets"))
    tag = identity(record, side, suite, engine, operation)
    pid, receivers, handles, bodies = targets(output, tag, suite)
    site = SITES[suite] + "::" + operation
    entry = re.compile(r"@\s*(\d+)\s+" + re.escape(site) + r" \(\d+ bytes\)\s+(.+)")
    decisions, pauses, channels = Counter(), Counter(), Counter()
    sources = {}
    prefix = f"[{pid}]["
    heap, collector, exit_heap = False, False, False
    for line in log.read_text().splitlines():
        if not line.startswith(prefix):
            raise ValueError(f"Unexpected HotSpot process in {log}")
        group, _, text = line[len(prefix):].partition("] ")
        channel = group.strip()
        channels[channel] += 1
        if channel == "class,load" and BOUNDARY not in sources:
            name, _, origin = text.partition(" source: ")
            sources[name] = unquote(origin)
        elif channel == "jit,inlining" and BOUNDARY not in sources and site in text:
            if edge := entry.search(text):
                decisions[" ".join(edge.groups())] += 1
        elif channel == "gc":
            if text == "Using G1":
                collector = True
            elif " Pause " in text:
                pause = re.fullmatch(r"GC\(\d+\) Pause (\w+) .* [\d.]+ms", text)
                if not pause:
                    raise ValueError(f"Incomplete GC pause in {log}")
                if BOUNDARY not in sources:
                    pauses[pause[1]] += 1
        elif channel == "gc,heap,exit":
            heap |= text == "Heap"
            exit_heap |= text.strip().startswith("class space ")
    if not (collector and heap and exit_heap and channels["jit,inlining"] and channels["jit,compilation"]):
        raise ValueError(f"Missing JIT or GC evidence in {log}")
    app = record["classpaths"][suite][engine][side][0]["name"]
    origin = sources.get(SITES[suite], "")
    if (not origin.endswith("/" + app) or sources.get(BOUNDARY) != origin
            or any(sources.get(t) != origin for t in receivers)
            or not bodies.issubset(sources)):
        raise ValueError(f"Wrong classes loaded in {log}")
    return dict(pid=int(pid), revision=record["revisions"][side]["revision"], site=site, callsites=dict(decisions),
                receivers=len(receivers), handles=len(handles), bodies=len(bodies), pauses=dict(pauses),
                events=fingerprint(log), targets=fingerprint(output))


def collect(folder, record):
    names = {"-".join(key) + ext for key in cases() for ext in (".inlining.log", ".targets")}
    files = {f.name for f in folder.iterdir() if f.name.endswith((".inlining.log", ".targets"))}
    if files != names:
        raise ValueError(f"Missing or unexpected diagnostic files {sorted(files ^ names)}")
    return {"-".join(key): inspect(folder, record, *key) for key in cases()}


def verify(folder, record):
    if record.get("profile") != "standard" or collect(folder, record) != record.get("diagnostics"):
        raise ValueError("JIT/GC replay differs from the collected standard run")


def summary(rows):
    lines = ["", "## Untimed HotSpot diagnostics", "",
             "Each JVM repeats setup after the probe to count distinct receiver, handle and body classes. "
             "All receivers and bodies must already be loaded. These counts do not establish megamorphism.",
             "Inlining events include all compilation tiers and retries. The BCI is in the caller of the listed method. "
             "G1 pauses include setup and controls. Both counts stop before the independent inspection. "
             "None of these processes contributes to JMH or allocation budgets.",
             "", "| Revision | Probe | Method | Classes R/H/B | BCI and inlining events | G1 pauses |",
             "| --- | --- | --- | ---: | --- | ---: |"]
    for label, row in rows.items():
        classes = "/".join(str(row[k]) for k in ("receivers", "handles", "bodies"))
        events = ", ".join(f"{key} ×{count}" for key, count in sorted(row["callsites"].items())) or "unobserved"
        lines.append(f"| {row['revision'][:8]} | {label.split('-')[2]} | {row['site']} | {classes} "
                     f"| {events} | {sum(row['pauses'].values())} |")
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    folder = parser.parse_args().folder
    result = json.loads((folder / "measurements.json").read_text())
    verify(folder, result)
    print(summary(result["diagnostics"]))
