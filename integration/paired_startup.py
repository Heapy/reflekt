"""Record and replay fresh JVMs for paired standard runs, independently of timing budgets."""
from itertools import chain
import json
import re

from benchmark import JAVA, cold_mains, first_use_sample
from benchmark_inputs import CLASSPATH_PROTOCOL, fingerprint, raw_json, resolved_jars, same

# Keep the numerical sampling protocols unchanged. A missing recording is never a legacy run.
PREFIX = "cold-v1-"


def inputs(folder, side, report):
    same(report.get("classpathProtocol"), CLASSPATH_PROTOCOL, "fresh JVM classpath protocol")
    engines = cold_mains(report["suite"])
    classpaths = {engine: report["artifacts"][engine]["classpath"] for engine in engines}
    bytecode = {engine: fingerprint(folder / f"{engine}.bytecode.txt") for engine in engines}
    identity = {k: report[k] for k in ("revision", "published", "suite", "profile", "settings", "platform",
                                       "java", "workload", "runtimePair", "startupProtocol")}
    return dict(**identity, side=side, jvmArgs=JAVA[1:], classpaths=classpaths, bytecode=bytecode)


def save(folders, paths, reports, observations):
    receipts = {}
    for side, rows in observations.items():
        identity = inputs(folders[side], side, reports[side])
        same({engine: resolved_jars(cp) for engine, cp in paths[side].items()},
             identity["classpaths"], "fresh JVM launch classpaths")
        path = folders[side] / "observations.json"
        path.write_text(json.dumps(dict(inputs=identity, cold=rows), indent=2, allow_nan=False) + "\n")
        receipts[side] = fingerprint(path)
    # Rewriting a single side's raw data and summaries must still conflict with its peer.
    for report in reports.values():
        report["observations"] = receipts


def replay(folder, side, report, rounds, *, required):
    path = folder / "observations.json"
    expected = report["profile"] == "standard" and bool(rounds)
    if not str(report.get("runtimePair")).startswith(PREFIX):
        if "observations" in report or path.exists() or path.is_symlink() or (required and expected):
            raise ValueError("Missing or unexpected paired fresh JVM evidence")
        return None
    if not expected or path.is_symlink() or not path.is_file():
        raise ValueError("Missing or unexpected paired fresh JVM observations")
    receipts = report.get("observations")
    if not isinstance(receipts, dict) or set(receipts) != {"before", "after"} or side not in receipts:
        raise ValueError("Incomplete paired fresh JVM receipts")
    same(receipts[side], fingerprint(path), "fresh JVM fingerprint")
    raw = raw_json(path)
    if not isinstance(raw, dict) or set(raw) != {"inputs", "cold"} or not isinstance(raw["cold"], list):
        raise ValueError("Invalid fresh JVM recording")
    same(raw["inputs"], inputs(folder, side, report), "fresh JVM inputs")
    mains = cold_mains(report["suite"])
    samples = {engine: [] for engine in mains}
    order = []
    last = 0
    for (engine, _, first), row in zip(chain.from_iterable(rounds), raw["cold"], strict=True):
        if not isinstance(row, dict) or set(row) != {"case", "main", "startNs", "endNs", "stdout"}:
            raise ValueError("Invalid fresh JVM observation")
        start, end, output = row["startNs"], row["endNs"], row["stdout"]
        if (row["case"] != engine or row["main"] != list(mains[engine])
                or type(start) is not int or type(end) is not int or not last <= start < end < 2**63
                or not isinstance(output, str) or not re.fullmatch(r"[1-9][0-9]{0,18}\n", output)):
            raise ValueError(f"Invalid fresh JVM observation for {engine}")
        samples[engine].append(first_use_sample(start, end, output))
        order.append((side == first, start, end))
        last = end
    same(report["cold"], samples, "fresh JVM samples")
    return receipts, order


def check_pair(before, after):
    if before.keys() != after.keys():
        raise ValueError("Different paired fresh JVM suites")
    last = 0
    for suite, (receipts, order) in before.items():
        peers, other = after[suite]
        same(receipts, peers, "paired fresh JVM receipts")
        for a, b in zip(order, other, strict=True):
            first, second = (a, b) if a[0] else (b, a)
            if not first[0] or second[0] or first[1] < last or second[1] < first[2]:
                raise ValueError(f"Wrong paired fresh JVM launch order in {suite}")
            last = second[2]
