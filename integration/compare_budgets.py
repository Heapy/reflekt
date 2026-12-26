"""Compare baseline and candidate measurements collected sequentially on one JVM runner."""
import argparse
from fractions import Fraction
import json
from math import sqrt
from pathlib import Path
import random
from statistics import mean, median, variance

from benchmark import JAVA, PROFILES
from export_benchmarks import OPERATIONS

ENGINES = ("reflekt", "reflektLite", "reflektFull")
T95 = {2: 12.7062047364, 3: 4.3026527299}


def measured(path):
    return json.loads(path.read_text())


def fork_means(metric, settings):
    samples = metric["rawData"]
    forks, _, iterations, _, _ = settings
    if len(samples) != forks or any(len(group) != iterations for group in samples):
        raise ValueError("Incomplete fork data")
    return [mean(group) for group in samples]


def read_run(folder, revision, profile, builds_only=False):
    result = {}
    environments = set()
    settings = PROFILES[profile]
    duration = {"smoke": "100 ms", "quick": "300 ms", "standard": "1 s"}[profile]
    for suite in (("scale",) if builds_only else ("api", "dispatch", "scale")):
        data = measured(folder / suite / "measurements.json")
        if data["revision"] != revision or data.get("dirty", False):
            raise ValueError(f"{folder} has dirty or mismatched {suite} measurements")
        environments.add((data["platform"], data["java"], json.dumps(data.get("published"), sort_keys=True)))
        if suite == "scale":
            count, trials = {"smoke": (3, 1), "quick": (500, 3), "standard": (500, 11)}[profile]
            scale = data["results"][str(count)]
            if scale["reflekt"]["size"]["providers"] != count:
                raise ValueError("A narrow index cannot be used to meet full-index budgets")
            for engine in ("full", "reflekt"):
                for phase in ("clean", "incremental"):
                    if len(scale[engine][phase]) != trials:
                        raise ValueError("Incomplete build measurements")
            result[suite] = scale
            result["daemon"] = data.get("daemon")
            continue
        if data["profile"] != profile or tuple(data["settings"]) != settings or data["suite"] != suite:
            raise ValueError(f"Different measurement profiles for {suite}")
        result[suite] = {}
        for engine in ENGINES:
            cases = {}
            for entry in measured(folder / suite / f"jmh-{engine}.json"):
                name = entry["benchmark"].split(".")[-1]
                if (name in cases or entry["mode"] != "avgt" or entry["threads"] != 1
                        or entry["jvmArgs"] != JAVA[1:] or entry["warmupIterations"] != settings[1]
                        or entry["warmupTime"] != duration or entry["measurementTime"] != duration
                        or entry["secondaryMetrics"]["gc.alloc.rate.norm"]["scoreUnit"] != "B/op"
                        or entry["primaryMetric"]["scoreUnit"] != "ns/op" or entry["jmhVersion"] != "1.37"):
                    raise ValueError(f"Unexpected JMH settings in {engine}.{name}")
                cases[name] = (fork_means(entry["primaryMetric"], settings),
                               fork_means(entry["secondaryMetrics"]["gc.alloc.rate.norm"], settings))
            cold = [sample["firstUseMs"] for sample in data["cold"][engine]]
            if set(cases) != OPERATIONS[suite] or len(cold) != settings[-1]:
                raise ValueError(f"Incomplete {suite} results for {engine}")
            result[suite][engine] = (cases, cold)
    if len(environments) != 1:
        raise ValueError("Host, JDK or artifacts changed during measurements")
    result["platform"], result["java"], _ = environments.pop()
    return result


def margin(a, b, factor):
    """95% interval for how far the candidate exceeds its budget. The unit is a JVM fork."""
    if len(a) < 2:
        return None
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


def report(before, after, profile, builds_only=False):
    if before["platform"] != after["platform"] or before["java"] != after["java"]:
        raise ValueError("Compare only runs collected on the same host and JVM")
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
    if builds_only:
        return rows
    for suite in ("api", "dispatch"):
        for engine in ENGINES:
            (base, a), (head, b) = [item[suite][engine] for item in (before, after)]
            label = f"{suite} · {engine}"
            add(f"{label} first use", "ms", median(a), median(b), "≤ +5%", median_margin(a, b, 1.05))
            for name in sorted(base.keys() - {"direct"}):
                (a, a_alloc), (b, b_alloc) = base[name], head[name]
                add(f"{label} {name}", "ns/op", mean(a), mean(b), "≤ +5%", margin(a, b, 1.05))
                add(f"{label} {name}", "B/op", mean(a_alloc), mean(b_alloc), "+0", margin(a_alloc, b_alloc, 1))
    return rows


def summary(rows, args):
    lines = ["# Reflekt Architecture 2.0", "",
             f"Compared `{args.before[:9]}` with `{args.after[:9]}` on one runner using the {args.profile} profile.", ""]
    if args.profile != "standard":
        lines += ["Preview only. Use the standard profile to assess budgets.", ""]
    lines += ["For times and allocations the last numeric column gives the 95% interval for the candidate "
              "minus the allowed value. Positive values exceed the budget. A range crossing zero is inconclusive.",
              "", "Warm intervals use independent fork means. Bootstrapping resamples fresh JVM starts independently "
              "and interleaved builds by complete four-condition rounds. Historical sequential runs use independent "
              "draws per revision. Clean overhead subtracts the matching Full build median. "
              "A ratio above 1.25 between the larger and smaller control medians invalidates that comparison. "
              "Sizes are exact.",
              "", "| Metric | Unit | Before | After | Budget | Excess | Result |",
              "|---|---|---:|---:|---:|---:|---|"]
    for row in rows:
        interval = row["interval"]
        excess = "–" if interval is None else " … ".join(f"{n:+.4g}" for n in dict.fromkeys(interval))
        lines.append(f"| {row['metric']} | {row['unit']} | {row['before']:.3f} | {row['after']:.3f} | "
                     f"{row['budget']} | {excess} | {row['verdict']} |")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    parser.add_argument("--profile", required=True, choices=PROFILES)
    parser.add_argument("--builds-only", action="store_true")
    args = parser.parse_args()
    base = read_run(args.folder / "before", args.before, args.profile, args.builds_only)
    head = read_run(args.folder / "after", args.after, args.profile, args.builds_only)
    rows = report(base, head, args.profile, args.builds_only)
    (args.folder / "budgets.json").write_text(json.dumps(rows, indent=2, allow_nan=False) + "\n")
    (args.folder / "summary.md").write_text(summary(rows, args))


if __name__ == "__main__":
    main()
