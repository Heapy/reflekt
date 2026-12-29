"""Compare baseline and candidate measurements collected sequentially on one JVM runner."""
import argparse
from collections import Counter
from fractions import Fraction
import json
from math import isfinite, sqrt
from pathlib import Path
import random
import re
from statistics import mean, median, variance

import benchmark_typed as typed
import gradle_timing
import matrix_allocations as callers
import paired_startup
from allocation_samples import read_allocations
from benchmark import API, PROFILES, check_dependencies
from benchmark_forks import elapsed
from benchmark_inputs import raw_json
from benchmark_scale import check_application, check_size
from benchmark_pair import (ADAPTER_ENGINES, BUILD_PROTOCOL, ENGINES as BUILD_ENGINES, PROFILES as BUILD_PROFILES,
                            daemon_pairs, trial_order)
from benchmark_runtime_pair import (CACHE_ORDER_PROTOCOL, CACHE_SHARDS, CALL_SHARDS, CASES, CLASSES, MISSES_PROTOCOL, SELECTIONS,
                                    aggregate, engines, methods_for, paired_settings, schedule, validate_entry, verify_cache)
from benchmark_workload import archived_workload, dependencies, require_same

ENGINES = ("reflekt", "reflektLite", "reflektFull")
T95 = {2: 12.7062047364, 3: 4.3026527299, 4: 3.1824463053, 10: 2.2621571629, 12: 2.2009851601}


def measured(path):
    return json.loads(path.read_text())


def fork_means(metric, settings):
    samples = metric["rawData"]
    forks, _, iterations, _, _ = settings
    if len(samples) != forks or any(len(group) != iterations for group in samples):
        raise ValueError("Incomplete fork data")
    return [mean(group) for group in samples]


def checked_dependencies(work, engine, artifact, data):
    jars = dependencies(work, artifact, data)
    if "classpathProtocol" in data:
        # A valid fingerprint for each remaining jar cannot prove that none were dropped.
        sizes = artifact["size"]["dependencies"] if "size" in artifact else artifact["jars"]
        try:
            check_dependencies(engine, sizes, allow_legacy="runtime" in data["published"])
        except RuntimeError as error:
            raise ValueError(str(error)) from error
    return jars


def validate_builds(data, work, profile):
    count, warmups, trials = BUILD_PROFILES[profile]
    verified = "classpathProtocol" in data
    if verified or work.get("origin") == "fixture" or "warmups" in data or "daemon" in data:
        if (type(data.get("daemon")) is not int or data["daemon"] <= 0
                or type(data.get("warmups")) is not int or data["warmups"] != warmups):
            raise ValueError("Invalid daemon or warmup count for paired builds")
    scale = data["results"][str(count)]
    adapters = data.get("adapterBuilds", False)
    engines = ADAPTER_ENGINES if adapters is True else BUILD_ENGINES
    if (type(adapters) is not bool or set(scale) != set(engines)
            or (adapters and not (verified and "series" in data))):
        raise ValueError("Incomplete or unexpected build engines")
    work["jars"] = {name: checked_dependencies(work, name, scale[name], data) for name in engines}
    for engine in engines:
        size = scale[engine]["size"]
        indexed = engine in ENGINES
        check_size(size, engine, count)
        apps = {}
        for phase in ("clean", "incremental"):
            samples = scale[engine][phase]
            if len(samples) != trials:
                raise ValueError("Incomplete build measurements")
            previous = 0
            for sample in samples:
                if "buildPair" in data and (type(sample.get("daemon")) is not int or sample["daemon"] != data["daemon"]):
                    raise ValueError(f"Different Gradle daemon for {engine} {phase}")
                elapsed(sample, "kotlinMs")
                if data.get("buildProtocol") == BUILD_PROTOCOL:
                    previous = gradle_timing.validate(sample, engine, phase == "clean", previous)
                elif "gradle" in sample:
                    raise ValueError("Gradle timing evidence requires build protocol 3")
                if verified:
                    check_application(sample, engine, phase, size, apps)
        if verified and not indexed:
            # Both the Full and Lite controls must match between revisions and across JVMs.
            controls = work.setdefault("controlApplications", {})
            if controls.setdefault(engine, apps) != apps:
                raise ValueError(f"Unstable {engine} control")
    return scale


def read_builds(data, work, profile):
    if "series" not in data and "buildPair" not in data and "buildProtocol" not in data:
        return dict(scale=validate_builds(data, work, profile), daemon=data.get("daemon"))
    pair, entries = data.get("buildPair"), data.get("series")
    protocol = data.get("buildProtocol")
    if "buildProtocol" in data and (type(protocol) is not int or protocol not in (2, BUILD_PROTOCOL)):
        raise ValueError("Invalid daemon pair protocol")
    count = 3 if protocol is None else daemon_pairs(profile, data.get("adapterBuilds", False))
    if (not isinstance(pair, str) or not re.fullmatch("[a-f0-9]{32}", pair)
            or not isinstance(entries, list) or len(entries) != count
            or data.get("profile") != profile or "classpathProtocol" not in data
            or {"daemon", "warmups", "results"}.intersection(data)):
        raise ValueError("Missing or inconsistent build series")
    daemons, series = set(), []
    expected = None
    for i, entry in enumerate(entries):
        if (not isinstance(entry, dict) or set(entry) != {"id", "daemon", "warmups", "results"}
                or type(entry["id"]) is not int or entry["id"] != i):
            raise ValueError("Incomplete or reordered build series")
        scale = validate_builds({**data, **entry}, work, profile)
        if entry["daemon"] in daemons:
            raise ValueError("Gradle daemon reused between build series")
        daemons.add(entry["daemon"])
        # Within a series, validate_builds checks every application against the first of each phase.
        identity = {engine: (row["size"], row["runtimeJars"], row["clean"][0]["application"],
                             row["incremental"][0]["application"]) for engine, row in scale.items()}
        if expected is not None and expected != identity:
            raise ValueError("Build outputs or dependencies changed between daemon pairs")
        expected = identity
        series.append(scale)
    return dict(buildPair=pair, buildProtocol=protocol, daemons=daemons, series=series)


def miss_protocol(protocol, digest):
    # f260cc83 added the platform loader before the protocol was bumped. Protocol 4 therefore
    # has two published layouts. Never infer one from the number of surviving measurements.
    first = "5995c10d6d94195a2f97e704a88f1ce1d747647c731e52512956aa98560da607"
    cumulative = "2f0fb2188ca6f57836c119715ca53e82ebf6ff75eeb30d3292bb756fcde14787"
    platform = "9a4464b91812f45297c52778285465a5eea05db3510bf94c58c068f094277f92"
    if not isinstance(digest, str) or not re.fullmatch("[0-9a-f]{64}", digest):
        raise ValueError("Invalid misses workload digest")
    if protocol == 4:
        if digest == platform:
            return MISSES_PROTOCOL
        if digest != cumulative:
            raise ValueError("Unknown protocol 4 misses workload")
    if ((protocol < 4 and digest == platform)
            or (protocol == MISSES_PROTOCOL and digest in (first, cumulative))):
        raise ValueError("Misses workload conflicts with the recorded protocol")
    return protocol


def check_miss_inventory(folder, data, tested, methods, forks):
    required = set(tested)
    for field in ("artifacts", "cold", "warm"):
        if not isinstance(data.get(field), dict) or data[field].keys() != required:
            raise ValueError(f"Unexpected misses engines in {field}")
    for engine, cases in data["warm"].items():
        if not isinstance(cases, dict) or cases.keys() != methods:
            raise ValueError(f"Unexpected misses summary for {engine}")
    if {p.name for p in folder.glob("jmh-*.json")} != {f"jmh-{engine}.json" for engine in tested}:
        raise ValueError("Unexpected misses aggregate files")
    expected = {f"{i}/{engine}-{case}.json" for i in range(forks) for engine in tested for case in methods}
    raw = folder / "forks"
    if {p.relative_to(raw).as_posix() for p in raw.rglob("*.json")} != expected:
        raise ValueError("Unexpected misses raw forks")


def read_run(folder, revision, profile, builds_only=False, *, selection=None, require_cold_evidence=False):
    result = {"workloads": {}, "allocationInputs": {}}
    environments = set()
    jvms = set()
    suites = ("scale",) if builds_only else ("api", "dispatch", "scale")
    for suite in (SELECTIONS[selection] if selection else suites):
        reader = raw_json if (folder / suite / "observations.json").exists() else measured
        data = reader(folder / suite / "measurements.json")
        if data["revision"] != revision or data.get("dirty", False):
            raise ValueError(f"{folder} has dirty or mismatched {suite} measurements")
        protocol = data.get("classpathProtocol")
        if result.setdefault("classpathProtocol", protocol) != protocol:
            raise ValueError("Mixed runtime classpath protocols")
        identity = {k: data[k] for k in ("revision", "published", "dirty", "classpathProtocol") if k in data}
        if result.setdefault("identity", identity) != identity:
            raise ValueError("Inconsistent revision identity")
        environments.add((data["platform"], data["java"], json.dumps(data.get("published"), sort_keys=True)))
        work = data["workload"] if "workload" in data else archived_workload(revision, suite)
        if not work.get("sha256") or not work.get("kotlin"):
            raise ValueError(f"Incomplete workload identity for {suite}")
        result["workloads"][suite] = work
        if suite == "scale":
            result.update(read_builds(data, work, profile))
            if data.get("buildProtocol") == BUILD_PROTOCOL:
                logs = folder / suite / data["buildPair"]
                for row in data["series"]:
                    gradle_timing.check_selection(logs / str(row["id"]), row["daemon"])
            continue
        pair = data.get("runtimePair")
        protocol = data.get("startupProtocol", 1)
        if (type(protocol) is not int or result.setdefault("startupProtocol", protocol) != protocol
                or not pair and protocol != 1):
            raise ValueError("Mixed startup protocols")
        layout = miss_protocol(protocol, work["sha256"]) if suite == "misses" else protocol
        expected = schedule(suite, profile, layout, selection=selection)
        settings = (*paired_settings(profile, selection, suite, protocol)[:-1], len(expected["cold"]))
        methods = set(methods_for(suite, selection, layout))
        if data["profile"] != profile or tuple(data["settings"]) != settings or data["suite"] != suite:
            raise ValueError(f"Different measurement profiles for {suite}")
        if (result.setdefault("runtimePair", pair) != pair or ((selection or work["origin"] == "fixture") and not pair)
                or bool(pair) != ("schedule" in data) or (pair and data["schedule"] != expected)):
            raise ValueError(f"Inconsistent runtime audit schedule for {suite}")
        tested = engines(suite, selection)
        fresh = paired_startup.replay(folder / suite, folder.name, data, expected["cold"], required=require_cold_evidence)
        if fresh is not None:
            result.setdefault("freshJvms", {})[suite] = fresh
        if suite == "cache":
            verify_cache(folder / suite, data, selection)
        if suite == typed.SUITE:
            result["caller"] = typed.read_mx(folder / suite, folder.name, data, profile, settings[0])
        elif protocol in (callers.PROTOCOL, CACHE_ORDER_PROTOCOL):
            result["caller"] = callers.read(folder / suite, folder.name, data, profile, tested, methods, settings[0])
            result["probe"] = data["caller"]
        elif ("caller" in data or (folder / suite / "caller").exists()
              or any((folder / suite / "forks").rglob("*.mx"))):
            raise ValueError("Unexpected caller data for a legacy protocol")
        if suite == "misses":
            check_miss_inventory(folder / suite, data, tested, methods, settings[0])
        work["jars"] = {engine: checked_dependencies(work, engine, data["artifacts"][engine], data) for engine in tested}
        result[suite] = {}
        for engine in tested:
            cases = {}
            for entry in measured(folder / suite / f"jmh-{engine}.json"):
                name = entry["benchmark"].split(".")[-1]
                benchmark = f"{CLASSES[suite]}.{name}"
                if suite == typed.SUITE:
                    name = f"{name}-{entry.get('params', {}).get('count')}"
                elif suite == "cache":
                    count = entry.get("params", {}).get("count")
                    name = f"{name}-{count}-{entry.get('threads')}"
                elif suite == "misses":
                    name = f"{name}-{entry.get('threads')}"
                if name in cases or name not in methods:
                    raise ValueError(f"Unexpected JMH operation in {engine}.{name}")
                validate_entry(entry, benchmark, settings, **CASES.get(name, {}))
                jvms.add(tuple(entry.get(field) for field in ("jdkVersion", "vmName", "vmVersion")))
                if pair:
                    summary = data["warm"][engine][name]
                    if (entry != aggregate(folder / suite, engine, suite, name, profile, selection, protocol)
                            or entry["primaryMetric"]["score"] != summary["ns"]
                            or entry["secondaryMetrics"]["gc.alloc.rate.norm"]["score"] != summary["bytes"]):
                        raise ValueError(f"Aggregate differs from raw forks in {engine}.{name}")
                if engine in ENGINES:
                    result["allocationInputs"][suite, engine, name] = (
                        data["artifacts"][engine].get("classpath"), data["warm"][engine][name]["bytes"])
                cases[name] = (fork_means(entry["primaryMetric"], settings),
                               fork_means(entry["secondaryMetrics"]["gc.alloc.rate.norm"], settings))
            launches = data["cold"][engine]
            if set(cases) != methods or not isinstance(launches, list) or len(launches) != len(expected["cold"]):
                raise ValueError(f"Incomplete {suite} results for {engine}")
            timings = [elapsed(sample) for sample in launches]
            if selection == "startup":
                result.setdefault("startupWall", {})[suite, engine] = [wall for _, wall in timings]
            result[suite][engine] = (cases, [first for first, _ in timings])
    if len(jvms) > 1:
        raise ValueError("JMH fork JVM changed during measurements")
    if len({work["kotlin"] for work in result["workloads"].values()}) != 1:
        raise ValueError("Kotlin compiler changed between workloads")
    result["jmhJvm"] = next(iter(jvms), None)
    if len(environments) != 1:
        raise ValueError("Host, JDK or artifacts changed during measurements")
    result["platform"], result["java"], _ = environments.pop()
    return result


def paired_interval(deltas):
    """Student's t interval over independent JVM pairs, one contrast per pair."""
    radius = T95[len(deltas)] * sqrt(variance(deltas) / len(deltas))
    return mean(deltas) - radius, mean(deltas) + radius


def margin(a, b, factor, *, paired=False):
    """95% interval for how far the candidate exceeds its budget. The unit is a JVM fork."""
    if paired and len(a) != len(b):
        raise ValueError("Incomplete paired forks")
    if min(len(a), len(b)) < 2:
        return None
    if paired:
        return paired_interval([y - factor * x for x, y in zip(a, b)])
    estimate = mean(b) - factor * mean(a)
    # The smaller of the two degrees of freedom is conservative for independent unequal variances.
    radius = T95[min(len(a), len(b))] * sqrt(variance(b) / len(b) + factor**2 * variance(a) / len(a))
    return estimate - radius, estimate + radius


def bootstrap_interval(a, b, contrast, paired):
    """Resample all conditions in an interleaved round with the same draw."""
    if paired and len(a) != len(b):
        raise ValueError("Incomplete paired measurements")
    if min(len(a), len(b)) < 2:
        return None
    rng = random.Random(42)
    if paired:
        rounds = list(zip(a, b))
        draws = (zip(*rng.choices(rounds, k=len(rounds))) for _ in range(10000))
    else:
        # Preserve the draw order of historical sequential runs.
        reverse = ((rng.choices(b, k=len(b)), rng.choices(a, k=len(a))) for _ in range(10000))
        draws = ((x, y) for y, x in reverse)
    samples = sorted(contrast(x, y) for x, y in draws)
    return samples[249], samples[9750]


def median_margin(a, b, factor, statistic=median, *, paired=False):
    if paired:
        # Cross-multiply so an exact 30% reduction in integer milliseconds stays on the boundary.
        ratio = Fraction(str(factor))

        def contrast(x, y):
            return (statistic(y) * ratio.denominator - statistic(x) * ratio.numerator) / ratio.denominator

        return bootstrap_interval(a, b, contrast, True)
    return bootstrap_interval(a, b, lambda x, y: statistic(y) - factor * statistic(x), False)


def status(interval):
    if interval is None:
        return "unmeasured"
    low, high = interval
    return "met" if high <= 0 else "missed" if low > 0 else "uncertain"


def allocation_change(before, after, profile):
    if any(len(side) != PROFILES[profile][0] for side in (before, after)):
        raise ValueError("Incomplete fork data")
    a, b = [[mean(f["bytes"]) / f["operations"] for f in side] for side in (before, after)]
    interval = margin(a, b, 1)
    return dict(before=mean(a), after=mean(b), interval=interval,
                verdict=status(interval) if profile == "standard" else "preview")


def adjusted_margin(a, b, x, y, *, cold, paired):
    """Sensitivity to a multiplicative host shift estimated from the unchanged control x -> y."""
    groups = (a, b, x, y)
    if len({len(group) for group in groups}) != 1 or min(map(min, groups)) <= 0:
        raise ValueError("Incomplete or non-positive timing controls")
    if len(a) < 2:
        return None
    if cold:
        rng = random.Random(42)
        if paired:
            rounds = list(zip(*groups))
            samples = (zip(*rng.choices(rounds, k=len(rounds))) for _ in range(10000))
        else:
            samples = ((rng.choices(group, k=len(group)) for group in groups) for _ in range(10000))
        estimates = (map(median, sample) for sample in samples)
        values = sorted(candidate * old / new - 1.05 * base for base, candidate, old, new in estimates)
        return values[249], values[9750]
    if paired:
        adjusted = [candidate * old / new for candidate, old, new in zip(b, x, y)]
        return margin(a, adjusted, 1.05, paired=True)
    # Historical forks cannot be paired. Propagate sampling error of all four independent means.
    base, candidate, old, new = map(mean, groups)
    estimate = candidate * old / new - 1.05 * base
    gradient = (-1.05, old / new, candidate / new, -candidate * old / new**2)
    error = sum(g**2 * variance(group) / len(group) for g, group in zip(gradient, groups))
    radius = T95[len(a)] * sqrt(error)
    return estimate - radius, estimate + radius


def assess_control(row, metric, before, after, movement, adjusted):
    raw = row.setdefault("rawVerdict", row["verdict"])
    drift = movement is not None and (movement[0] > 0 or movement[1] < 0)
    row.setdefault("controls", []).append(dict(metric=metric, before=before, after=after, interval=movement,
                                              drift=drift, adjustedInterval=adjusted,
                                              adjustedVerdict="preview" if raw == "preview" else status(adjusted)))
    if raw == "preview":
        return
    if drift and status(adjusted) != raw:
        row["verdict"] = "incomparable"
        row["reason"] = f"Control drift changes the conclusion: {metric}"
    elif row["verdict"] == "met" and status(adjusted) != "met":
        row["verdict"] = "uncertain"
        row["reason"] = f"Pass depends on control noise: {metric}"


def assess_controls(row, a, b, controls, *, paired, cold=False):
    statistic, interval = (median, median_margin) if cold else (mean, margin)
    row["paired"] = paired
    for metric, x, y in controls:
        movement = interval(x, y, 1, paired=paired)
        adjusted = adjusted_margin(a, b, x, y, cold=cold, paired=paired)
        assess_control(row, metric, statistic(x), statistic(y), movement, adjusted)


def build_pairs(scale, phase, engine="reflekt", control="full"):
    return [(x["kotlinMs"], y["kotlinMs"]) for x, y in zip(scale[engine][phase], scale[control][phase])]


def overhead(pairs):
    return median(x for x, _ in pairs) - median(y for _, y in pairs)


def invalid_control(x, y):
    return min(x, y) <= 0 or max(x, y) > 1.25 * min(x, y)


def adjusted_overhead(base, candidate, old_control, new_control):
    return (10 * candidate * old_control - 7 * base * new_control) / (10 * new_control)


def build_comparison(a, b, *, paired=False, profile="standard"):
    """Historical intervals are conditional on a single pair of warmed JVMs."""
    x, y = [[full for _, full in samples] for samples in (a, b)]
    if invalid_control(median(x), median(y)):
        original = "incomparable" if profile == "standard" else "preview"
        return dict(verdict=original, interval=None, legacyVerdict=original, reason="Clean Full control ratio exceeds 1.25")
    interval = median_margin(a, b, 0.7, overhead, paired=paired)
    original = status(interval) if profile == "standard" else "preview"
    result = dict(verdict=original, interval=interval, legacyVerdict=original, paired=paired)

    # Resample both Full controls jointly with their Reflekt observations.
    def adjusted_contrast(old, new):
        return adjusted_overhead(overhead(old), overhead(new), median(y for _, y in old), median(y for _, y in new))

    adjusted = bootstrap_interval(a, b, adjusted_contrast, paired)
    assess_control(result, "Full clean control", median(x), median(y), median_margin(x, y, 1, paired=paired), adjusted)
    return result


def daemon_comparison(old, new, x, y, profile, *, control="Full"):
    pairs = list(zip(old, new, x, y))
    if len(pairs) not in (3, 10, 12) or not all(len(values) == len(pairs) for values in (old, new, x, y)):
        raise ValueError("Incomplete independent daemon pairs")
    if any(invalid_control(a, b) for a, b in zip(x, y)):
        return dict(verdict="incomparable" if profile == "standard" else "preview", interval=None,
                    daemonPairs=len(pairs), reason=f"Clean {control} control ratio exceeds 1.25 in a daemon pair")
    raw = [(10 * b - 7 * a) / 10 for a, b, _, _ in pairs]
    corrected = [adjusted_overhead(*pair) for pair in pairs]
    interval = paired_interval(raw)
    result = dict(verdict=status(interval) if profile == "standard" else "preview", interval=interval, paired=True,
                  daemonPairs=len(pairs), margins=raw, adjustedMargins=corrected)
    assess_control(result, f"{control} clean control", mean(x), mean(y), margin(x, y, 1, paired=True),
                   paired_interval(corrected))
    return result


def check_build_order(before, after):
    """Both revisions run sequentially on one host. Replay the collector's rotation."""
    previous = 0
    for offset, (left, right) in enumerate(zip(before, after, strict=True)):
        pair = {"before": left, "after": right}
        engines = ADAPTER_ENGINES if "lite" in left else BUILD_ENGINES
        for trial in range(len(left["full"]["clean"])):
            for side, engine in trial_order(trial + offset, engines):
                row = pair[side][engine]
                previous = gradle_timing.validate(row["clean"][trial], engine, True, previous)
                previous = gradle_timing.validate(row["incremental"][trial], engine, False, previous)


def build_series(before, after):
    if ("series" in before) != ("series" in after):
        raise ValueError("Cannot mix historical and replicated builds")
    if "series" in before:
        if before["buildProtocol"] != after["buildProtocol"]:
            raise ValueError("Different daemon pair protocols")
        if before["buildPair"] != after["buildPair"]:
            raise ValueError("Different paired build runs")
        if before["daemons"] & after["daemons"]:
            raise ValueError("A daemon cannot be shared between revisions")
        if before["buildProtocol"] == BUILD_PROTOCOL:
            check_build_order(before["series"], after["series"])
        return before["series"], after["series"]
    paired = before.get("daemon") is not None
    if paired != (after.get("daemon") is not None):
        raise ValueError("Cannot mix paired and independent builds")
    if paired and before["daemon"] == after["daemon"]:
        raise ValueError("A daemon cannot be shared between revisions")
    return [before["scale"]], [after["scale"]]


def runtime(size):
    jars = size["dependencies"]
    names = [name for name in jars if name.startswith(("runtime-", "reflekt-"))]
    if not any(name.startswith(("runtime-", "reflekt-runtime-")) for name in names):
        raise ValueError("Missing runtime")
    return sum(jars[name] for name in names)


def bytes_row(label, a, b, profile, paired, source):
    interval = margin(a, b, 1, paired=paired)
    return dict(metric=label, unit="B/op", before=mean(a), after=mean(b), budget="+0", interval=interval,
                verdict=status(interval) if profile == "standard" else "preview", source=source)


def paired_allocations(label, before, after, profile, paired, *, threads=1):
    gc = bytes_row(label, before[1], after[1], profile, paired, "JMH GC")
    caller = bytes_row(label, before[2], after[2], profile, paired, "ThreadMXBean")
    # Average per-worker latency cannot recover aggregate throughput with multiple workers.
    if (threads == 1 and paired and gc["verdict"] == "missed"
            and all(value == 0 for sample in (before, after) for value in sample[2])):
        a, b = [[size * 1e9 / ns for size, ns in zip(sizes, times, strict=True)]
                for times, sizes, _ in (before, after)]
        gc["rate"] = dict(before=mean(a), after=mean(b), interval=margin(a, b, 1, paired=True))
    return gc, caller


def allocation_rows(key, a, b, profile, paired, trials):
    suite, engine, name = key
    label = f"{suite} · {engine} {name}"
    gc = bytes_row(label, a, b, profile, paired, "JMH GC")
    if trials is None:
        return [gc]
    thread = allocation_change(**trials[key], profile=profile)
    return [dict(metric=label, unit="B/op", budget="+0", source="ThreadMXBean", **thread), gc]


def build_rows(before, after, profile):
    series = build_series(before, after)
    models = series[0][0]
    rows = []

    def observe(label, unit, a, b):
        rows.append(dict(metric=label, unit=unit, before=a, after=b, budget="monitor", interval=None,
                         verdict="observed" if profile == "standard" else "preview"))

    def size_check(label, a, b, goal, excess):
        interval = [excess / 1024] * 2
        rows.append(dict(metric=label, unit="KiB", before=a / 1024, after=b / 1024, budget=goal, interval=interval,
                         verdict=status(interval) if profile == "standard" else "preview"))

    def observe_medians(engine, name, medians):
        label = name if engine == "reflekt" else f"{engine} " + name[0].lower() + name[1:]
        observe(label, "ms", *map(mean, medians))
        if profile == "standard" and "series" in before:
            changes = [b - a for a, b in zip(*medians, strict=True)]
            rows[-1].update(daemonChanges=changes, changeInterval=paired_interval(changes))

    def observe_times(engine):
        for phase, metric, name in (("incremental", "kotlinMs", "One-file Kotlin edit"),
                                    ("clean", "wallMs", "Clean build wall time"),
                                    ("incremental", "wallMs", "One-file build wall time")):
            samples = [[run[engine][phase] for run in side] for side in series]
            if any(metric not in trial for side in samples for run in side for trial in run):
                continue
            medians = [[median(trial[metric] for trial in run) for run in side] for side in samples]
            observe_medians(engine, name, medians)

    def observe_lifecycle(engine, control):
        # Match the budget's statistical unit. Each daemon contributes one difference of medians.
        for phase, prefix in (("clean", "Clean"), ("incremental", "One-file")):
            for name, value in (("Gradle overhead", lambda sample: sample["wallMs"]),
                                ("overhead outside compileKotlin", gradle_timing.outside)):
                medians = [[median(value(s) for s in run[engine][phase]) - median(value(s) for s in run[control][phase])
                            for run in side] for side in series]
                observe_medians(engine, f"{prefix} {name}", medians)
            index = [[median(gradle_timing.duration(s, "indexReflekt") for s in run[engine][phase])
                      for run in side] for side in series]
            observe_medians(engine, f"{prefix} indexReflekt task", index)

    for engine in models:
        main = engine == "reflekt"
        sizes = [side[0][engine].get("size", {}) for side in series]
        if all("jarBytes" in item for item in sizes):
            label = "Application JAR" if main else f"{engine} application JAR"
            observe(label, "KiB", *(item["jarBytes"] / 1024 for item in sizes))
        if all("dependencies" in item for item in sizes):
            own = [runtime(item) if engine in ENGINES else 0 for item in sizes]
            observe(f"{engine} external JARs", "KiB",
                    *((sum(s["dependencies"].values()) - local) / 1024 for s, local in zip(sizes, own)))
        if engine not in ENGINES:
            controls = [mean(median(t["kotlinMs"] for t in run[engine]["clean"]) for run in side) for side in series]
            observe(f"{engine.title()} clean control", "ms", *controls)
            if "series" in before:
                observe_times(engine)
            continue
        a, b = map(runtime, sizes)
        if main:
            observe("Minimal runtime", "KiB", a / 1024, b / 1024)
        else:
            observe(f"{engine} runtime", "KiB", a / 1024, b / 1024)
        a, b = [item["indexCompressedBytes"] for item in sizes]
        if main:
            size_check("Compressed full index", a, b, "−50%", b - a / 2)
        else:
            observe(f"{engine} compressed index", "KiB", a / 1024, b / 1024)
        control = "lite" if engine == "reflektLite" else "full"
        clean = [[build_pairs(run, "clean", engine, control) for run in side] for side in series]
        a, b = [[overhead(samples) for samples in side] for side in clean]
        x, y = [[median(ref for _, ref in samples) for samples in side] for side in clean]
        if profile == "standard" and min(a) <= 0:
            raise ValueError(f"Baseline overhead must be positive to compare reductions for {engine}")
        if "series" in before:
            comparison = daemon_comparison(a, b, x, y, profile, control=control.title())
        else:
            comparison = build_comparison(clean[0][0], clean[1][0], paired=before.get("daemon") is not None, profile=profile)
        label = "Clean Kotlin overhead" if main else f"{engine} clean Kotlin overhead"
        rows.append(dict(metric=label, unit="ms", before=mean(a), after=mean(b), budget="−30%", **comparison))
        observe_times(engine)
        if before.get("buildProtocol") == BUILD_PROTOCOL:
            observe_lifecycle(engine, control)
    return rows


def report(before, after, profile, builds_only=False, *, trials=None, selection=None):
    if before["platform"] != after["platform"] or before["java"] != after["java"]:
        raise ValueError("Compare only runs collected on the same host and JVM")
    require_same({"before": before.get("workloads"), "after": after.get("workloads")})
    if selection:
        return runtime_rows(before, after, profile, selection=selection)
    rows = build_rows(before, after, profile)
    if not builds_only:
        rows.extend(runtime_rows(before, after, profile, trials=trials))
    return rows


def timing_row(label, a, b, controls, profile, interleaved, *, cold=False):
    unit, statistic, interval = ("ms", median, median_margin) if cold else ("ns/op", mean, margin)
    excess = interval(a, b, 1.05, paired=interleaved)
    row = dict(metric=label, unit=unit, before=statistic(a), after=statistic(b), budget="≤ +5%",
               interval=excess, verdict=status(excess) if profile == "standard" else "preview")
    assess_controls(row, a, b, controls, paired=interleaved, cold=cold)
    return row


def borrowed_rows(data, profile, *, suite="borrowed"):
    from benchmark_borrowed import ENGINES as routes, SIDES
    from borrowed_checks import unsupported
    shapes = tuple(case for group in CALL_SHARDS[suite].values() for case in group)
    expected = {(engine, case) for engine in routes for case in shapes}
    if set(data) != expected:
        raise ValueError(f"Missing or unexpected {suite} call measurements")
    forks = paired_settings(profile, None, suite)[0]
    for (engine, case), pair in data.items():
        for key, sample in zip(SIDES, pair, strict=True):
            if unsupported(key, engine, case):
                if sample is not None:
                    raise ValueError("An unsupported numeric conversion cannot supply a baseline")
            elif (not sample or len(sample) != 3 or any(len(values) != forks for values in sample)
                  or any(not isfinite(x) or x < 0 for values in sample for x in values)):
                raise ValueError(f"Incomplete or invalid {key} {engine} {case} JVM samples")
    rows = []
    for case in shapes:
        for engine, reference in (("reflekt", "full"), ("reflektLite", "lite")):
            before, after = data[engine, case]
            if before is None:
                continue
            label = f"{suite} · {engine} {case}"
            x, y = data[reference, case]
            control = (f"{suite} · {reference} {case}", x[0], y[0])
            rows.append(timing_row(label, before[0], after[0], [control], profile, True))
            rows.extend(paired_allocations(label, before, after, profile, True))
    return rows


def compare_borrowed(folder, before, after, profile, *, output=None, suite="borrowed"):
    from benchmark_borrowed import read_shard
    output = output or folder
    output.mkdir(parents=True, exist_ok=True)
    (output / "budget-status.json").unlink(missing_ok=True)
    samples = {}
    identity = None
    for name in CALL_SHARDS[suite]:
        current, panel = read_shard(folder / f"{suite}-{name}-{profile}", name, before, after, profile, suite=suite)
        if identity is not None and current != identity:
            raise ValueError(f"{suite} shards used different compiler, JVM or workload inputs")
        if samples.keys() & panel.keys():
            raise ValueError(f"Duplicate {suite} shard measurements")
        identity = current
        samples.update(panel)
    rows = borrowed_rows(samples, profile, suite=suite)
    return save_budget(output, rows, before, after, profile, suite, verified_classpath=True)


def runtime_rows(before, after, profile, *, trials=None, selection=None):
    if before.get("startupProtocol", 1) != after.get("startupProtocol", 1):
        raise ValueError("Cannot compare different startup protocols")
    if before.get("probe") != after.get("probe"):
        raise ValueError("Different matrix caller probes")
    interleaved = bool(before.get("runtimePair"))
    if before.get("runtimePair") != after.get("runtimePair"):
        raise ValueError("Different JMH and cold-start schedules")
    paired_startup.check_pair(before.get("freshJvms", {}), after.get("freshJvms", {}))
    if before.get("jmhJvm") != after.get("jmhJvm"):
        raise ValueError("JMH used different JVMs")
    rows = []

    for suite in (SELECTIONS[selection] if selection else ("api", "dispatch")):
        if selection == "startup":
            for engine in API:
                for key, times in (("process", [run["startupWall"][suite, engine] for run in (before, after)]),
                                   ("first use", [run[suite][engine][1] for run in (before, after)])):
                    if key == "first use" and engine in ENGINES:
                        continue
                    rows.append(dict(metric=f"{suite} · {engine} {key}", unit="ms",
                                     before=median(times[0]), after=median(times[1]), budget="monitor",
                                     interval=None, verdict="observed" if profile == "standard" else "preview"))
        for engine in engines(suite, selection):
            if engine not in ENGINES:
                continue
            (base, a), (head, b) = [item[suite][engine] for item in (before, after)]
            reference = "lite" if engine == "reflektLite" else "full"
            (ref_base, x), (ref_head, y) = [item[suite][reference] for item in (before, after)]
            label = f"{suite} · {engine}"
            if not selection or selection == "startup":
                control = (f"{suite} · {reference} first use", x, y)
                rows.append(timing_row(f"{label} first use", a, b, [control], profile, interleaved, cold=True))
            for name in sorted(base.keys() - {"direct"}):
                (a, a_alloc), (b, b_alloc) = base[name], head[name]
                controls = [(f"{suite} · {reference} {name}", ref_base[name][0], ref_head[name][0])]
                if "direct" in base:
                    controls.append((f"{label} direct", base["direct"][0], head["direct"][0]))
                rows.append(timing_row(f"{label} {name}", a, b, controls, profile, interleaved))
                if suite == typed.SUITE or before.get("startupProtocol") in (callers.PROTOCOL, CACHE_ORDER_PROTOCOL):
                    rows.extend(paired_allocations(f"{label} {name}", (a, a_alloc, before["caller"][engine, name]),
                                                   (b, b_alloc, after["caller"][engine, name]), profile, interleaved,
                                                   threads=CASES.get(name, {}).get("threads", 1)))
                else:
                    rows.extend(allocation_rows((suite, engine, name), a_alloc, b_alloc, profile, interleaved, trials))
    return rows


def bounds(values):
    return "–" if values is None else " … ".join(f"{n:+.4g}" for n in dict.fromkeys(values))


def decision(rows, before, after, profile, scope, *, protocol=None):
    checks = [row for row in rows if row["budget"] != "monitor"]
    if not checks:
        raise ValueError("No performance budgets were measured")
    counts = Counter(row["verdict"] for row in checks)
    blockers = [{key: row[key] for key in ("metric", "unit", "source", "verdict", "reason") if key in row}
                for row in checks if row["verdict"] != "met"]
    for row in checks:
        if "legacyVerdict" in row and row["verdict"] == "met":
            blockers.append(dict(metric=row["metric"], unit=row["unit"], verdict="ineligible",
                                 reason="Historical builds lack independent daemon pairs"))
    evidence = {}
    if scope == "handles" or scope in CACHE_SHARDS:
        methods = Counter(r["metric"] for r in checks if r["unit"] == "ns/op")
        observed = Counter(r["metric"] for r in checks if r.get("source") == "ThreadMXBean")
        supported = protocol == callers.PROTOCOL or (scope in CACHE_SHARDS and protocol == CACHE_ORDER_PROTOCOL)
        coverage = "verified" if supported and methods and observed == methods else "missing"
        evidence = dict(startupProtocol=protocol, callerAllocation=coverage)
        if coverage == "missing":
            blockers.append(dict(metric=scope, unit="B/op", source="ThreadMXBean", verdict="ineligible",
                                 reason="missing caller allocation"))
    rates = {r["metric"]: r["rate"] for r in checks if "rate" in r}
    if rates:
        evidence["allocationDiagnostics"] = rates
    return dict(before=before, after=after, profile=profile, scope=scope, checked=len(checks),
                met=profile == "standard" and not blockers, counts=counts, blockers=blockers, **evidence)


def summary(rows, outcome, *, verified_classpath=False):
    sharded = outcome["scope"] in CALL_SHARDS
    focused = sharded or outcome["scope"] in SELECTIONS
    host = "one runner per shard" if sharded else "one runner"
    counts = ", ".join(f"{n} {key}" for key, n in sorted(outcome["counts"].items()))
    lines = ["# Reflekt Architecture 2.0", "",
             f"Compared `{outcome['before'][:9]}` with `{outcome['after'][:9]}` on {host} "
             f"using the {outcome['profile']} profile.", "",
             f"**{outcome['scope']}** · {outcome['checked']} budget checks, {counts}.", ""]
    if "callerAllocation" in outcome:
        lines += [f"Runtime protocol {outcome['startupProtocol']}. Caller allocation evidence {outcome['callerAllocation']}.", ""]
    if outcome["scope"] == "startup":
        lines += ["Fresh JVM for each first use. The process measurement also includes launch and exit. "
                  "Filesystem caches remain warm. Original Full and Lite are controls.", ""]
    elif outcome["scope"] == "arity":
        lines += ["Kotlin KCallable.call receives a fresh array with the receiver and 0–10 boxed Int arguments. "
                  "Standard runs use 12 pairs per engine and arity. Allocation totals include boxing. "
                  "The boundary shard keeps arities 1, 2, 3 and 10 together.", ""]
    elif outcome["scope"] == "bodies":
        lines += ["KCallable.call with borrowed Java arrays or fresh Kotlin varargs. Constructors take 4 or 10 "
                  "arguments. Both methods take a receiver and three explicit arguments. Only Default3 declares "
                  "a default and only Checked3 uses a checked body in the candidate. Standard uses 12 paired "
                  "JVM forks per engine and case with separate Full and Lite controls.", ""]
    elif outcome["scope"] == "borrowed":
        lines += ["Each shape uses 12 paired JVM forks in the standard profile. The arity excludes the receiver. "
                  "The original index rejects Short for widen and widenMore on both adapters. Those four failures "
                  "are checked separately and supply no timing baseline. Each measured pair uses one host.", ""]
    elif outcome["scope"] == typed.SUITE:
        lines += ["Kotlin Function2.invoke on a pre-resolved method with one receiver class or a cycle of 32 "
                  "distinct classes. Standard uses 12 paired JVM forks for each shape and its Full control. "
                  "Lookup and the cast run only during setup.", ""]
    elif focused and any(row.get("source") == "ThreadMXBean" for row in rows):
        lines += ["The caller probe reuses each JMH application JAR. Every worker reports its own counters. "
                  "A JVM fork contributes one mean across all workers and measured batches.", ""]
    elif focused:
        lines += ["This selection covers warm calls and JMH GC only. It has no direct dispatch control, "
                  "fresh starts, caller allocation probe or build measurements.", ""]
    for row in rows:
        if row["metric"] == "Minimal runtime" and row["after"] > 200:
            lines += [f"Minimal runtime is {round((row['after'] - 200) * 1024):,} bytes above the advisory 200 KiB target.", ""]
    for row in outcome["blockers"]:
        if row["verdict"] in ("missed", "incomparable", "ineligible"):
            source = f" ({row['source']})" if "source" in row else ""
            reason = " · " + row["reason"] if "reason" in row else ""
            lines.append(f"- **{row['verdict']}** {row['metric']}{source} · {row['unit']}{reason}")
    lines.append("")
    if verified_classpath:
        lines += ["Resolved Reflekt JARs match their published SHA-256 digests. Both revisions use the same "
                  "third-party JARs in the same order for each workload and engine.", ""]
    if outcome["profile"] != "standard":
        lines += ["Preview only. Use the standard profile to assess budgets.", ""]
    if any(row.get("source") == "ThreadMXBean" for row in rows):
        lines += ["ThreadMXBean measures the caller in separate JVMs. JMH GC includes allocations in background "
                  "threads, which can create fractional differences proportional to elapsed time. Both use the "
                  "same +0 B/op limit. Inspect disagreements and inlining before attributing a regression.", ""]
    lines += ["For times and allocations the last numeric column gives the 95% interval for the candidate "
              "minus the allowed value. Positive values exceed the budget. A range crossing zero is inconclusive.",
              ""]
    builds_only = outcome["scope"] in ("builds", "adapters")
    if not builds_only and outcome["scope"] != "startup":
        lines.append("Warm intervals use JVM fork means. Interleaved measurements use paired fork differences.")
    if not focused and not builds_only:
        lines.append("Fresh starts resample complete rounds. Historical sequential runs use independent draws per revision.")
    if not focused:
        lines.append("Clean overhead subtracts the matching Full or Lite build median. A ratio above 1.25 between "
                     "the larger and smaller clean control medians invalidates that comparison. Sizes are exact.")
        for pairs in sorted({row["daemonPairs"] for row in rows if "daemonPairs" in row}):
            lines += ["", f"Build times average within-daemon medians from {pairs} independent daemon pairs. "
                      "The clean excess interval uses Student’s t on the paired overhead contrasts, one per pair. "
                      "The adjusted contrast scales candidate overhead by its pair’s control before/after ratio. "
                      "With few pairs this assumes roughly normal contrasts and has limited power."]
        for row in rows:
            if "legacyVerdict" in row:
                lines += ["", f"Historical build interval and original verdict **{row['legacyVerdict']}** apply "
                          "only to these JVMs. Resampling rounds cannot establish variation across independent "
                          "daemon pairs. Historical builds cannot certify the clean overhead budget."]
    lines += ["", "| Metric | Unit | Before | After | Budget | Excess | Result |",
              "|---|---|---:|---:|---:|---:|---|"]
    for row in rows:
        source = f" ({row['source']})" if "source" in row else ""
        precision = ".10g" if source else ".3f"
        lines.append(f"| {row['metric']}{source} | {row['unit']} | "
                     f"{row['before']:{precision}} | {row['after']:{precision}} | "
                     f"{row['budget']} | {bounds(row['interval'])} | {row['verdict']} |")
    if "allocationDiagnostics" in outcome:
        lines += ["", "## GC misses with zero measured caller allocations", "",
                  "Single-worker fork means of B/op divided by ns/op estimate process B/s. A paired 95% change "
                  "interval covering zero is consistent with a fixed background rate. It does not establish "
                  "the cause or waive either allocation limit.", "",
                  "| Metric | Before B/s | After B/s | Change B/s | Includes zero |", "|---|---:|---:|---:|---|"]
        for label, rate in outcome["allocationDiagnostics"].items():
            low, high = rate["interval"]
            lines.append(f"| {label} | {rate['before']:.6g} | {rate['after']:.6g} | "
                         f"{bounds(rate['interval'])} | {'yes' if low <= 0 <= high else 'no'} |")
    paired_builds = [row for row in rows if "daemonChanges" in row]
    if paired_builds:
        lines += ["", "## Paired build changes", "",
                  "Each value is the candidate median minus the baseline median for one daemon pair. "
                  "Intervals use Student’s t across pairs. These measurements have no acceptance threshold.", "",
                  "| Metric | Changes (ms) | 95% change interval (ms) |", "|---|---:|---:|"]
        for row in paired_builds:
            changes = ", ".join(f"{change:+.5g}" for change in row["daemonChanges"])
            lines.append(f"| {row['metric']} | {changes} | {bounds(row['changeInterval'])} |")
    if any("controls" in row for row in rows):
        protocol = ("Only build controls are shown." if builds_only else
                    "Interleaved forks. Source checks include generated fixtures."
                    if any(row.get("paired") and row["budget"] == "≤ +5%" for row in rows) else
                    "Historical independent forks and cold starts. Only checked-in workload sources can be verified.")
        lines += ["", "## Timing controls", "", protocol,
                  "Controls compare unchanged Full or Lite code and direct dispatch where measured. Drift means the 95% shift "
                  "interval excludes zero. The adjusted excess scales candidate times by the before/after control "
                  "ratio. It uses paired observations or, for historical warm calls, first-order error propagation. "
                  "If significant drift changes the conclusion the result is incomparable. A raw pass sensitive "
                  "to control noise is uncertain. Adjustment never promotes a result to a pass. CPU contention "
                  "and JIT timing can still affect individual forks. Allocation and size budgets stay independent.",
                  "", "| Metric | Control | Unit | Control shift | Drift | Raw | Adjusted excess | Adjusted |",
                  "|---|---|---|---:|---|---|---:|---|"]
        for row in rows:
            for control in row.get("controls", []):
                lines.append(f"| {row['metric']} | {control['metric']} | {row['unit']} | {bounds(control['interval'])} | "
                             f"{'yes' if control['drift'] else 'no'} | {row['rawVerdict']} | "
                             f"{bounds(control['adjustedInterval'])} | {control['adjustedVerdict']} |")
    return "\n".join(lines) + "\n"


def compare(folder, before, after, profile, *, builds_only=False, adapters=False, selection=None, output=None,
            details="", require_cold_evidence=False):
    output = output or folder
    output.mkdir(parents=True, exist_ok=True)
    # A failed replay must not leave the green decision of a previous run.
    result = output / "budget-status.json"
    result.unlink(missing_ok=True)
    if adapters and (not builds_only or selection):
        raise ValueError("Adapter build scope must be requested independently")
    base = read_run(folder / "before", before, profile, builds_only, selection=selection,
                    require_cold_evidence=require_cold_evidence)
    head = read_run(folder / "after", after, profile, builds_only, selection=selection,
                    require_cold_evidence=require_cold_evidence)
    for side in (base, head):
        if adapters != ("series" in side and "reflektFull" in side["series"][0]):
            raise ValueError("Build measurements do not match the requested scope")
    trials = None
    samples = folder / "allocations" / "measurements.json"
    if not builds_only and not selection and (samples.exists() or base["classpathProtocol"] is not None):
        trials = read_allocations(measured(samples), {"before": base, "after": head}, profile)
    rows = report(base, head, profile, builds_only, trials=trials, selection=selection)
    scope = "adapters" if adapters else "builds" if builds_only else "all"
    return save_budget(output, rows, before, after, profile, selection or scope,
                       verified_classpath=bool(base["classpathProtocol"]), details=details,
                       protocol=base.get("startupProtocol"))


def save_budget(output, rows, before, after, profile, scope, *, verified_classpath, details="", protocol=None):
    result = output / "budget-status.json"
    outcome = decision(rows, before, after, profile, scope, protocol=protocol)
    budgets = [{k: v for k, v in row.items() if k != "rate"} for row in rows]
    (output / "budgets.json").write_text(json.dumps(budgets, indent=2, allow_nan=False) + "\n")
    text = summary(rows, outcome, verified_classpath=verified_classpath)
    (output / "summary.md").write_text(text + details)
    result.write_text(json.dumps(outcome, indent=2, allow_nan=False) + "\n")
    return outcome


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    parser.add_argument("--profile", required=True, choices=PROFILES)
    scope = parser.add_mutually_exclusive_group()
    scope.add_argument("--builds-only", action="store_true")
    scope.add_argument("--adapter-builds", action="store_true")
    scope.add_argument("--selection", choices=SELECTIONS)
    for suite in CALL_SHARDS:
        scope.add_argument(f"--{suite}", dest="calls", action="store_const", const=suite,
                           help=f"Verify and compare all {suite} argument shards")
    parser.add_argument("--output", type=Path, help="Write replay results separately from the source artifact")
    parser.add_argument("--require-cold-evidence", action="store_true",
                        help="Require raw launch records when replaying standard cold-start budgets")
    parser.add_argument("--require-met", action="store_true",
                        help="Fail after writing the report unless every budget in the measured scope is met")
    args = parser.parse_args()
    if args.calls:
        outcome = compare_borrowed(args.folder, args.before, args.after, args.profile, output=args.output, suite=args.calls)
    else:
        outcome = compare(args.folder, args.before, args.after, args.profile,
                          builds_only=args.builds_only or args.adapter_builds,
                          adapters=args.adapter_builds, selection=args.selection, output=args.output,
                          require_cold_evidence=args.require_cold_evidence)
    if args.require_met and not outcome["met"]:
        raise SystemExit(f"Unmet {outcome['scope']} budgets. See budget-status.json.")


if __name__ == "__main__":
    main()
