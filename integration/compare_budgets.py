"""Compare baseline and candidate measurements collected sequentially on one JVM runner."""
import argparse
from collections import Counter
from fractions import Fraction
import json
from math import isfinite, sqrt
from pathlib import Path
import random
from statistics import mean, median, variance

from allocation_samples import read_allocations
from benchmark import API, PROFILES, check_dependencies
from benchmark_inputs import verified_sizes
from benchmark_pair import PROFILES as BUILD_PROFILES
from benchmark_runtime_pair import CLASSES, SELECTIONS, aggregate, methods_for, paired_settings, schedule, validate_entry
from benchmark_workload import archived_workload, dependencies, require_same

ENGINES = ("reflekt", "reflektLite", "reflektFull")
T95 = {2: 12.7062047364, 3: 4.3026527299, 12: 2.2009851601}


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
        if type(data.get("daemon")) is not int or data["daemon"] <= 0 or data.get("warmups") != warmups:
            raise ValueError("Invalid daemon or warmup count for paired builds")
    scale = data["results"][str(count)]
    work["jars"] = {name: checked_dependencies(work, name, scale[name], data)
                    for name in ("full", "reflekt")}
    for engine in ("full", "reflekt"):
        size = scale[engine]["size"]
        indexed = engine == "reflekt"
        index, directories, jar = (size.get(k) for k in ("indexCompressedBytes", "directories", "jarBytes"))
        if (not all(type(n) is int for n in (index, directories, jar, size.get("providers")))
                or not 0 <= index < jar or directories < 0
                or (index > 0) != indexed or (directories > 0) != indexed
                or size["providers"] != (count if indexed else 0)):
            raise ValueError(f"Invalid full-index or control size for {engine}")
        apps = {}
        for phase in ("clean", "incremental"):
            samples = scale[engine][phase]
            if len(samples) != trials:
                raise ValueError("Incomplete build measurements")
            for sample in samples:
                times = [sample.get(k) for k in ("kotlinMs", "wallMs")]
                if (any(type(x) not in (int, float) or not isfinite(x) or x <= 0 for x in times)
                        or times[0] > times[1]):
                    raise ValueError(f"Invalid {engine} {phase} compilation time")
                if verified:
                    app = sample.get("application", {})
                    if (app.get("name") != "scale.jar" or verified_sizes([app], {})["scale.jar"] <= 0
                            or (phase == "clean" and app["bytes"] != jar)
                            or apps.setdefault(phase, app["sha256"]) != app["sha256"]):
                        raise ValueError(f"Missing or inconsistent {engine} {phase} application")
        if verified:
            if apps["clean"] == apps["incremental"]:
                raise ValueError(f"Source edit did not change the {engine} application")
            if not indexed:
                # The unchanged Full control must also match between the two revisions.
                work["controlApplications"] = apps
    return scale


def read_run(folder, revision, profile, builds_only=False, *, selection=None):
    result = {"workloads": {}, "allocationInputs": {}}
    environments = set()
    jvms = set()
    suites = ("scale",) if builds_only else ("api", "dispatch", "scale")
    for suite in (SELECTIONS[selection] if selection else suites):
        data = measured(folder / suite / "measurements.json")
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
            result[suite] = validate_builds(data, work, profile)
            result["daemon"] = data.get("daemon")
            continue
        pair = data.get("runtimePair")
        protocol = data.get("startupProtocol", 1)
        if result.setdefault("startupProtocol", protocol) != protocol or (not pair and protocol != 1):
            raise ValueError("Mixed startup protocols")
        expected = schedule(suite, profile, protocol, selection=selection)
        settings = (*paired_settings(profile, selection)[:-1], len(expected["cold"]))
        methods = set(methods_for(suite, selection))
        if data["profile"] != profile or tuple(data["settings"]) != settings or data["suite"] != suite:
            raise ValueError(f"Different measurement profiles for {suite}")
        if (result.setdefault("runtimePair", pair) != pair or ((selection or work["origin"] == "fixture") and not pair)
                or bool(pair) != ("schedule" in data) or (pair and data["schedule"] != expected)):
            raise ValueError(f"Inconsistent runtime audit schedule for {suite}")
        work["jars"] = {engine: checked_dependencies(work, engine, data["artifacts"][engine], data) for engine in API}
        result[suite] = {}
        for engine in API:
            cases = {}
            for entry in measured(folder / suite / f"jmh-{engine}.json"):
                name = entry["benchmark"].split(".")[-1]
                if name in cases or name not in methods:
                    raise ValueError(f"Unexpected JMH operation in {engine}.{name}")
                validate_entry(entry, f"{CLASSES[suite]}.{name}", settings)
                jvms.add(tuple(entry.get(field) for field in ("jdkVersion", "vmName", "vmVersion")))
                if pair:
                    summary = data["warm"][engine][name]
                    if (entry != aggregate(folder / suite, engine, suite, name, profile, selection)
                            or entry["primaryMetric"]["score"] != summary["ns"]
                            or entry["secondaryMetrics"]["gc.alloc.rate.norm"]["score"] != summary["bytes"]):
                        raise ValueError(f"Aggregate differs from raw forks in {engine}.{name}")
                if engine in ENGINES:
                    result["allocationInputs"][suite, engine, name] = (
                        data["artifacts"][engine].get("classpath"), data["warm"][engine][name]["bytes"])
                cases[name] = (fork_means(entry["primaryMetric"], settings),
                               fork_means(entry["secondaryMetrics"]["gc.alloc.rate.norm"], settings))
            launches = data["cold"][engine]
            cold = [sample["firstUseMs"] for sample in launches]
            if selection == "startup":
                wall = [sample.get("wallMs") for sample in launches]
                if any(type(w) not in (int, float) or not isfinite(w) or w < start for w, start in zip(wall, cold)):
                    raise ValueError(f"Invalid fresh JVM wall time in {suite}.{engine}")
                result.setdefault("startupWall", {})[suite, engine] = wall
            if (set(cases) != methods or len(cold) != len(expected["cold"])
                    or any(not isfinite(value) or value <= 0 for value in cold)):
                raise ValueError(f"Incomplete {suite} results for {engine}")
            result[suite][engine] = (cases, cold)
    if len(jvms) > 1:
        raise ValueError("JMH fork JVM changed during measurements")
    if len({work["kotlin"] for work in result["workloads"].values()}) != 1:
        raise ValueError("Kotlin compiler changed between workloads")
    result["jmhJvm"] = next(iter(jvms), None)
    if len(environments) != 1:
        raise ValueError("Host, JDK or artifacts changed during measurements")
    result["platform"], result["java"], _ = environments.pop()
    return result


def margin(a, b, factor, *, paired=False):
    """95% interval for how far the candidate exceeds its budget. The unit is a JVM fork."""
    if paired and len(a) != len(b):
        raise ValueError("Incomplete paired forks")
    if min(len(a), len(b)) < 2:
        return None
    if paired:
        deltas = [y - factor * x for x, y in zip(a, b)]
        radius = T95[len(deltas)] * sqrt(variance(deltas) / len(deltas))
        return mean(deltas) - radius, mean(deltas) + radius
    estimate = mean(b) - factor * mean(a)
    # The smaller of the two degrees of freedom is conservative for independent unequal variances.
    radius = T95[min(len(a), len(b))] * sqrt(variance(b) / len(b) + factor**2 * variance(a) / len(a))
    return estimate - radius, estimate + radius


def median_margin(a, b, factor, statistic=median, *, paired=False):
    """Resample all conditions in an interleaved round with the same draw."""
    if paired and len(a) != len(b):
        raise ValueError("Incomplete paired measurements")
    if min(len(a), len(b)) < 2:
        return None
    rng = random.Random(42)
    if paired:
        rounds = list(zip(a, b))
        draws = (zip(*rng.choices(rounds, k=len(rounds))) for _ in range(10000))
        # Cross-multiply so an exact 30% reduction in integer milliseconds stays on the boundary.
        ratio = Fraction(str(factor))
        samples = sorted((statistic(y) * ratio.denominator - statistic(x) * ratio.numerator) / ratio.denominator
                         for x, y in draws)
    else:
        samples = sorted(statistic(rng.choices(b, k=len(b))) - factor * statistic(rng.choices(a, k=len(a)))
                         for _ in range(10000))
    return samples[249], samples[9750]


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


def assess_controls(row, a, b, controls, *, paired, cold=False):
    statistic, interval = (median, median_margin) if cold else (mean, margin)
    row["rawVerdict"] = row["verdict"]
    row["paired"] = paired
    row["controls"] = []
    for metric, x, y in controls:
        movement = interval(x, y, 1, paired=paired)
        adjusted = adjusted_margin(a, b, x, y, cold=cold, paired=paired)
        drift = movement is not None and (movement[0] > 0 or movement[1] < 0)
        row["controls"].append(dict(metric=metric, before=statistic(x), after=statistic(y), interval=movement,
                                    drift=drift, adjustedInterval=adjusted,
                                    adjustedVerdict="preview" if row["rawVerdict"] == "preview" else status(adjusted)))
        if row["rawVerdict"] == "preview":
            continue
        if drift and status(adjusted) != row["rawVerdict"]:
            row["verdict"] = "incomparable"
            row["reason"] = f"Control drift changes the conclusion: {metric}"
        elif row["verdict"] == "met" and status(adjusted) != "met":
            row["verdict"] = "uncertain"
            row["reason"] = f"Pass depends on control noise: {metric}"


def build_pairs(scale, phase):
    return [(x["kotlinMs"], y["kotlinMs"]) for x, y in zip(scale["reflekt"][phase], scale["full"][phase])]


def overhead(pairs):
    return median(x for x, _ in pairs) - median(y for _, y in pairs)


def build_comparison(a, b, *, paired=False):
    controls = [median(full for _, full in samples) for samples in (a, b)]
    if min(controls) <= 0 or max(controls) > 1.25 * min(controls):
        return dict(verdict="incomparable", interval=None)
    interval = median_margin(a, b, 0.7, overhead, paired=paired)
    return dict(verdict=status(interval), interval=interval)


def runtime(size):
    jars = size["dependencies"]
    names = [name for name in jars if name.startswith(("runtime-", "reflekt-"))]
    if not any(name.startswith(("runtime-", "reflekt-runtime-")) for name in names):
        raise ValueError("Missing runtime")
    return sum(jars[name] for name in names)


def allocation_rows(key, a, b, profile, paired, trials):
    suite, engine, name = key
    label = f"{suite} · {engine} {name}"
    interval = margin(a, b, 1, paired=paired)
    gc = dict(metric=label, unit="B/op", before=mean(a), after=mean(b), budget="+0", interval=interval,
              verdict=status(interval) if profile == "standard" else "preview", source="JMH GC")
    if trials is None:
        return [gc]
    thread = allocation_change(**trials[key], profile=profile)
    return [dict(metric=label, unit="B/op", budget="+0", source="ThreadMXBean", **thread), gc]


def report(before, after, profile, builds_only=False, *, trials=None, selection=None):
    if before["platform"] != after["platform"] or before["java"] != after["java"]:
        raise ValueError("Compare only runs collected on the same host and JVM")
    require_same({"before": before.get("workloads"), "after": after.get("workloads")})
    if selection:
        return runtime_rows(before, after, profile, selection=selection)
    # Only the interleaved harness records a dedicated Gradle daemon per revision.
    paired = before.get("daemon") is not None
    if paired != (after.get("daemon") is not None):
        raise ValueError("Cannot mix paired and independent builds")
    if paired and before["daemon"] == after["daemon"]:
        raise ValueError("A daemon cannot be shared between revisions")
    rows = []

    def add(label, unit, a, b, budget, interval=None):
        rows.append(dict(metric=label, unit=unit, before=a, after=b, budget=budget, interval=interval,
                         verdict=status(interval) if profile == "standard" else "preview"))

    sizes = [item["scale"]["reflekt"]["size"] for item in (before, after)]
    a, b = map(runtime, sizes)
    add("Minimal runtime", "KiB", a / 1024, b / 1024, "≤ 200 KiB", [(b / 1024) - 200] * 2)
    if all("jarBytes" in item for item in sizes):
        add("Application JAR", "KiB", *(item["jarBytes"] / 1024 for item in sizes), "monitor")
    a, b = [item["indexCompressedBytes"] for item in sizes]
    add("Compressed full index", "KiB", a / 1024, b / 1024, "−50%", [(b - a * 0.5) / 1024] * 2)
    a, b = [build_pairs(item["scale"], "clean") for item in (before, after)]
    if profile == "standard" and overhead(a) <= 0:
        raise ValueError("Baseline overhead must be positive to compare reductions")
    add("Full clean control", "ms", median(y for _, y in a), median(y for _, y in b), "monitor")
    comparison = build_comparison(a, b, paired=paired)
    add("Clean Kotlin overhead", "ms", overhead(a), overhead(b), "−30%", comparison["interval"])
    if profile == "standard":
        rows[-1]["verdict"] = comparison["verdict"]
    a, b = [[x for x, _ in build_pairs(item["scale"], "incremental")] for item in (before, after)]
    add("One-file Kotlin edit", "ms", median(a), median(b), "monitor")
    for phase, label in (("clean", "Clean build"), ("incremental", "One-file build")):
        samples = [side["scale"]["reflekt"][phase] for side in (before, after)]
        if all("wallMs" in trial for trials_for_run in samples for trial in trials_for_run):
            values = [median(trial["wallMs"] for trial in run) for run in samples]
            add(f"{label} wall time", "ms", *values, "monitor")
    if not builds_only:
        rows.extend(runtime_rows(before, after, profile, trials=trials))
    return rows


def runtime_rows(before, after, profile, *, trials=None, selection=None):
    if before.get("startupProtocol", 1) != after.get("startupProtocol", 1):
        raise ValueError("Cannot compare different startup protocols")
    interleaved = bool(before.get("runtimePair"))
    if before.get("runtimePair") != after.get("runtimePair"):
        raise ValueError("Different JMH and cold-start schedules")
    if before.get("jmhJvm") != after.get("jmhJvm"):
        raise ValueError("JMH used different JVMs")
    rows = []

    def timing(label, a, b, controls, *, cold=False):
        unit, statistic, interval = ("ms", median, median_margin) if cold else ("ns/op", mean, margin)
        excess = interval(a, b, 1.05, paired=interleaved)
        row = dict(metric=label, unit=unit, before=statistic(a), after=statistic(b), budget="≤ +5%",
                   interval=excess, verdict=status(excess) if profile == "standard" else "preview")
        assess_controls(row, a, b, controls, paired=interleaved, cold=cold)
        rows.append(row)

    for suite in (SELECTIONS[selection] if selection else ("api", "dispatch")):
        if selection == "startup":
            for engine in API:
                for key, times in (("process", [run["startupWall"][suite, engine] for run in (before, after)]),
                                   ("first use", [run[suite][engine][1] for run in (before, after)])):
                    if key == "first use" and engine in ENGINES:
                        continue
                    rows.append(dict(metric=f"{suite} · {engine} {key}", unit="ms",
                                     before=median(times[0]), after=median(times[1]), budget="monitor",
                                     interval=None, verdict="unmeasured"))
        for engine in ENGINES:
            (base, a), (head, b) = [item[suite][engine] for item in (before, after)]
            reference = "lite" if engine == "reflektLite" else "full"
            (ref_base, x), (ref_head, y) = [item[suite][reference] for item in (before, after)]
            label = f"{suite} · {engine}"
            if not selection or selection == "startup":
                timing(f"{label} first use", a, b, [(f"{suite} · {reference} first use", x, y)], cold=True)
            for name in sorted(base.keys() - {"direct"}):
                (a, a_alloc), (b, b_alloc) = base[name], head[name]
                controls = [(f"{suite} · {reference} {name}", ref_base[name][0], ref_head[name][0])]
                if "direct" in base:
                    controls.append((f"{label} direct", base["direct"][0], head["direct"][0]))
                timing(f"{label} {name}", a, b, controls)
                rows.extend(allocation_rows((suite, engine, name), a_alloc, b_alloc, profile, interleaved, trials))
    return rows


def bounds(values):
    return "–" if values is None else " … ".join(f"{n:+.4g}" for n in dict.fromkeys(values))


def decision(rows, before, after, profile, scope):
    checks = [row for row in rows if row["budget"] != "monitor"]
    if not checks:
        raise ValueError("No performance budgets were measured")
    counts = Counter(row["verdict"] for row in checks)
    blockers = [{key: row[key] for key in ("metric", "unit", "source", "verdict", "reason") if key in row}
                for row in checks if row["verdict"] != "met"]
    return dict(before=before, after=after, profile=profile, scope=scope, checked=len(checks),
                met=profile == "standard" and not blockers, counts=counts, blockers=blockers)


def summary(rows, outcome, *, verified_classpath=False):
    focused = outcome["scope"] in SELECTIONS
    counts = ", ".join(f"{n} {key}" for key, n in sorted(outcome["counts"].items()))
    lines = ["# Reflekt Architecture 2.0", "",
             f"Compared `{outcome['before'][:9]}` with `{outcome['after'][:9]}` on one runner "
             f"using the {outcome['profile']} profile.", "",
             f"**{outcome['scope']}** · {outcome['checked']} budget checks, {counts}.", ""]
    if outcome["scope"] == "startup":
        lines += ["Fresh JVM for each first use. The process measurement also includes launch and exit. "
                  "Filesystem caches remain warm. Original Full and Lite are controls.", ""]
    elif focused:
        lines += ["This selection covers warm calls and JMH GC only. It has no direct dispatch control, "
                  "fresh starts, caller allocation probe or build measurements.", ""]
    for row in outcome["blockers"]:
        if row["verdict"] in ("missed", "incomparable"):
            source = f" ({row['source']})" if "source" in row else ""
            lines.append(f"- **{row['verdict']}** {row['metric']}{source} · {row['unit']}")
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
              "", "Warm intervals use JVM fork means. Interleaved measurements use paired fork differences."]
    if not focused:
        lines += ["Fresh starts and four-condition builds resample complete rounds. Historical sequential runs "
                  "use independent draws per revision. Clean overhead subtracts the matching Full build median. "
                  "A ratio above 1.25 between the larger and smaller clean control medians invalidates that comparison. "
                  "Sizes are exact."]
    lines += ["", "| Metric | Unit | Before | After | Budget | Excess | Result |",
              "|---|---|---:|---:|---:|---:|---|"]
    for row in rows:
        source = f" ({row['source']})" if "source" in row else ""
        precision = ".10g" if source else ".3f"
        lines.append(f"| {row['metric']}{source} | {row['unit']} | "
                     f"{row['before']:{precision}} | {row['after']:{precision}} | "
                     f"{row['budget']} | {bounds(row['interval'])} | {row['verdict']} |")
    if any("controls" in row for row in rows):
        protocol = ("Interleaved forks. Source checks include generated fixtures."
                    if any(row.get("paired") for row in rows) else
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


def compare(folder, before, after, profile, *, builds_only=False, selection=None, output=None, details=""):
    output = output or folder
    output.mkdir(parents=True, exist_ok=True)
    # A failed replay must not leave the green decision of a previous run.
    result = output / "budget-status.json"
    result.unlink(missing_ok=True)
    base = read_run(folder / "before", before, profile, builds_only, selection=selection)
    head = read_run(folder / "after", after, profile, builds_only, selection=selection)
    trials = None
    samples = folder / "allocations" / "measurements.json"
    if not builds_only and not selection and (samples.exists() or base["classpathProtocol"] is not None):
        trials = read_allocations(measured(samples), {"before": base, "after": head}, profile)
    rows = report(base, head, profile, builds_only, trials=trials, selection=selection)
    outcome = decision(rows, before, after, profile, selection or ("builds" if builds_only else "all"))
    (output / "budgets.json").write_text(json.dumps(rows, indent=2, allow_nan=False) + "\n")
    text = summary(rows, outcome, verified_classpath=bool(base["classpathProtocol"]))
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
    scope.add_argument("--selection", choices=SELECTIONS)
    parser.add_argument("--output", type=Path, help="Write replay results separately from the source artifact")
    parser.add_argument("--require-met", action="store_true",
                        help="Fail after writing the report unless every budget in the measured scope is met")
    args = parser.parse_args()
    outcome = compare(args.folder, args.before, args.after, args.profile, builds_only=args.builds_only,
                      selection=args.selection, output=args.output)
    if args.require_met and not outcome["met"]:
        raise SystemExit(f"Unmet {outcome['scope']} budgets. See budget-status.json.")


if __name__ == "__main__":
    main()
