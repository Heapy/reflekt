"""Interleave baseline and candidate processes for each cold start and each JMH method."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import platform
import random
from statistics import mean
import subprocess
from uuid import uuid4

from benchmark import API, JAVA, PROFILES, endpoints, first_use, prepare_api, run_jmh
from benchmark_inputs import ROOT, consumer, inputs, verify_inputs
from benchmark_workload import dependencies, require_same, workload
from benchmark_forks import CLASSES as BASE_CLASSES, OPERATIONS as BUDGETS, merge_forks, validate_entry
from benchmark_matrix import ENGINES, RECEIVERS, arities
from benchmark_misses import MISS_TARGETS, install_misses, verify_miss_controls, verify_misses

# Paired starts are independent of JMH warm-up. Use equal numbers of both launch orders.
STARTUP_PROTOCOL = 2
SIDES = ("before", "after")
CLASSES = {**BASE_CLASSES,
           "generic": "perf.CallableFeatures", "cache": "perf.Receivers", "misses": "perf.ClassMisses"}
SELECTIONS = {
    "startup": dict.fromkeys(("api", "dispatch"), ()),
    "lookup": dict.fromkeys(("api", "dispatch"), ("findAndInvoke",)),
    "defaults": dict.fromkeys(("api", "dispatch"), ("invokeDefault",)),
    "focus": dict.fromkeys(("api", "dispatch"), ("findAndInvoke", "invokeDefault", "read")),
    "construction": {"api": ("construct", "findAndConstruct", "invoke")},
}
MATRICES = {"generic": "calls", "cache": "receivers", "misses": None}
CACHE_CASES = {f"invokePair-{count}-{threads}": dict(count=count, threads=threads)
               for count in RECEIVERS for threads in (1, 4, 16)}
MISS_CASES = {f"{target}-{threads}": dict(threads=threads)
              for target in MISS_TARGETS for threads in (1, 16)}
CASES = {**CACHE_CASES, **MISS_CASES}
OPERATIONS = {**BUDGETS, "generic": ("generic",), "cache": tuple(CACHE_CASES), "misses": tuple(MISS_CASES)}


def engines(suite):
    if suite == "misses":
        return ("full", "reflektFull", "lite", "reflektLite")
    return ENGINES if suite in MATRICES else API


def methods_for(suite, selection):
    return SELECTIONS[selection][suite] if selection else sorted(OPERATIONS[suite])


def paired_settings(profile, selection):
    settings = PROFILES[profile]
    if selection == "startup":
        return (0, 0, 0, "0s", settings[-1])
    if profile == "standard" and selection in ("lookup", "defaults"):
        # Bimodal dispatch and scalar replacement need more independent JIT decisions.
        return (12, *settings[1:])
    return settings


def schedule(suite, profile, startup_protocol=STARTUP_PROTOCOL, *, selection=None):
    """Shuffle conditions inside rounds but alternate which side runs first for each condition."""
    rng = random.Random(42)
    forks, _, _, _, starts = paired_settings(profile, selection)
    choices = engines(suite)
    if type(startup_protocol) is not int or startup_protocol not in (1, STARTUP_PROTOCOL):
        raise ValueError(f"Unknown startup protocol {startup_protocol!r}")
    if (selection and selection != "startup") or suite in MATRICES:
        starts = 0
    elif startup_protocol == 2 and profile == "standard":
        starts = 120

    def rounds(names, count):
        cases = list(enumerate(names))
        for i in range(count):
            # Keep each unchanged control near its target, with the same revision order.
            order = []
            rng.shuffle(cases)
            for j, name in cases:
                for engine in rng.sample(choices, len(choices)):
                    order.append([engine, name, SIDES[(i + j) % 2]])
            yield order
    return dict(cold=list(rounds(["firstUse"], starts)), warm=list(rounds(methods_for(suite, selection), forks)))


def prepare(projects, folders, suite, info):
    if suite == "dispatch":
        for project in projects.values():
            endpoints(project)
    if suite == "cache":
        for project in projects.values():
            endpoints(project, max(RECEIVERS), pair=True)
    if suite == "generic":
        for project in projects.values():
            arities(project)
    if suite == "misses":
        for project in projects.values():
            install_misses(project)
    work = require_same({key: workload(project, suite) for key, project in projects.items()})
    paths, artifacts = {key: {} for key in projects}, {key: {} for key in projects}
    for key, project in projects.items():
        folders[key].mkdir(parents=True, exist_ok=True)
        for engine in engines(suite):
            paths[key][engine], artifacts[key][engine] = prepare_api(
                project, engine, dispatch=suite in ("dispatch", "cache"), output=folders[key],
                matrix=MATRICES.get(suite), published=info[key]["published"], allow_legacy=key == "before")
            if suite == "misses":
                verify_misses(paths[key][engine], engine, folders[key])
    for engine in engines(suite):
        require_same({key: dependencies(work, data[engine], info[key]) for key, data in artifacts.items()})
        if suite == "misses":
            verify_miss_controls({key: data[engine]["classpath"] for key, data in artifacts.items()})
    return work, paths, artifacts


def aggregate(folder, engine, suite, name, profile, selection=None):
    benchmark = f"{CLASSES[suite]}.{name.partition('-')[0]}"
    return merge_forks(folder, engine, name, benchmark, paired_settings(profile, selection), **CASES.get(name, {}))


def write(target, data):
    target.write_text(json.dumps(data, indent=2, allow_nan=False) + "\n")


def collect(paths, folders, reports, suite, profile, audit, *, selection=None):
    plan = schedule(suite, profile, selection=selection)
    run = paired_settings(profile, selection)
    settings = (1, *run[1:])
    for report in reports.values():
        report.update(runtimePair=audit, schedule=plan, startupProtocol=STARTUP_PROTOCOL,
                      settings=(*run[:-1], len(plan["cold"])),
                      cold={engine: [] for engine in engines(suite)}, warm={})
    for phase, rounds in plan.items():
        for i, current in enumerate(rounds):
            for engine, name, first in current:
                for key in (SIDES if first == "before" else reversed(SIDES)):
                    cp = paths[key][engine]
                    if phase == "cold":
                        main = "perf.FirstUse" if suite == "api" else CLASSES[suite]
                        reports[key]["cold"][engine].append(first_use(cp, main))
                    else:
                        destination = folders[key] / "forks" / str(i)
                        destination.mkdir(parents=True, exist_ok=True)
                        benchmark = f"{CLASSES[suite]}.{name.partition('-')[0]}"
                        case = CASES.get(name, {})
                        entry, = run_jmh(cp, benchmark, destination / f"{engine}-{name}.json", settings, **case)
                        validate_entry(entry, benchmark, settings, **case)
    for key, folder in folders.items():
        for engine in engines(suite):
            methods = methods_for(suite, selection)
            combined = {name: aggregate(folder, engine, suite, name, profile, selection) for name in methods}
            write(folder / f"jmh-{engine}.json", list(combined.values()))
            reports[key]["warm"][engine] = {
                name: dict(ns=data["primaryMetric"]["score"], error=None,
                           bytes=data["secondaryMetrics"]["gc.alloc.rate.norm"]["score"])
                for name, data in combined.items()}
        write(folder / "measurements.json", reports[key])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    group = parser.add_mutually_exclusive_group()
    for selection in SELECTIONS:
        group.add_argument(f"--{selection}", action="store_const", const=selection, dest="selection")
    for suite in MATRICES:
        group.add_argument(f"--{suite}", action="store_const", const=suite, dest="suite")
    args = parser.parse_args()
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    info = {key: inputs(root) for key, root in roots.items()}
    if any(identity["dirty"] for identity in info.values()):
        raise ValueError("A paired runtime audit requires clean checkouts")
    env = dict(java=subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
               platform=f"{platform.system()} {platform.machine()}", profile=args.profile, settings=PROFILES[args.profile])
    audit = uuid4().hex
    with ExitStack() as stack:
        prepared = {}
        suites = (args.suite,) if args.suite else SELECTIONS.get(args.selection, ("api", "dispatch"))
        for suite in suites:
            folders = {key: args.output.resolve() / key / suite for key in roots}
            projects = {key: stack.enter_context(consumer("jmh-pair-", root)) for key, root in roots.items()}
            work, paths, artifacts = prepare(projects, folders, suite, info)
            reports = {key: dict(**info[key], **env, suite=suite, workload=work, artifacts=artifacts[key])
                       for key in roots}
            prepared[suite] = paths, folders, reports
        for suite, arguments in prepared.items():
            for key, root in roots.items():
                verify_inputs(info[key], root)
            collect(*arguments, suite, args.profile, audit, selection=args.selection)
    for key, root in roots.items():
        verify_inputs(info[key], root)
    if args.suite or (args.selection and args.selection != "startup"):
        summarize_pair(args.output, args.profile, info, args.suite or args.selection)
    if args.selection:
        from compare_budgets import compare
        details = "" if args.selection == "startup" else "\n" + (args.output / "summary.md").read_text()
        compare(args.output, info["before"]["revision"], info["after"]["revision"], args.profile,
                selection=args.selection, details=details)


def summarize_pair(output, profile, info, suite):
    from compare_budgets import margin
    title = {"generic": "generic metadata reads", "cache": "calls with two arguments across receivers",
             "misses": "constructor lookups on unindexed classes",
             "construction": "constructor lookup, construction and invocation",
             "lookup": "member lookup and invocation", "defaults": "named default calls",
             "focus": "member lookup, default arguments and property reads"}[suite]
    lines = [f"# Paired {title}", "",
             f"{profile} • {info['before']['revision']} → {info['after']['revision']}", "",
             "Intervals show the mean paired change after minus before, across fresh JVM forks. "
             "Use Full and Lite as unchanged controls. Only standard runs support comparisons.", ""]
    if suite == "misses":
        lines += ["Each call converts a dynamic class and counts its constructors. "
                  "The bootstrap class AtomicBoolean retries the weak cache on each miss. "
                  "The internal Kotlin class Unindexed can cache the miss in ClassValue. "
                  "reflektFull invokes the Full provider and reflektLite returns a native Lite mirror.", ""]
    workloads = ([(work, name) for work, names in SELECTIONS[suite].items() for name in names] if suite in SELECTIONS
                 else [(suite, name) for name in OPERATIONS[suite]])
    for work, name in workloads:
        if suite in SELECTIONS:
            lines.extend([f"## {work} · {name}", ""])
        case = CASES.get(name)
        if suite == "misses":
            threads = case["threads"]
            lines.extend([f"## {name.partition('-')[0]}, {threads} thread{'s' if threads > 1 else ''}", ""])
        elif case is not None:
            lines.extend([f"## {case['count']} receivers, {case['threads']} threads", ""])
        lines.extend(["| Engine | Before ns/op | After ns/op | Δ 95% ns/op | Before B/op | After B/op |",
                      "| --- | ---: | ---: | ---: | ---: | ---: |"])
        for engine in engines(work):
            before, after = [aggregate(output / side / work, engine, work, name, profile, suite) for side in SIDES]
            a, b = [list(map(mean, x["primaryMetric"]["rawData"])) for x in (before, after)]
            x, y = [m["secondaryMetrics"]["gc.alloc.rate.norm"]["score"] for m in (before, after)]
            interval = "n/a"
            if profile == "standard":
                low, high = margin(a, b, 1, paired=True)
                interval = f"[{low:.2f}, {high:.2f}]"
            lines.append(f"| {engine} | {mean(a):.2f} | {mean(b):.2f} | {interval} | {x:.2f} | {y:.2f} |")
        lines.append("")
    (output / "summary.md").write_text("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
