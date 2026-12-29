"""Interleave baseline and candidate processes for each cold start and each JMH method."""
import argparse
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import platform
import random
import shutil
from statistics import mean
import subprocess
from uuid import uuid4
from zipfile import ZipFile

import benchmark_typed as typed
import matrix_allocations as callers
import paired_startup
import receiver_order
from benchmark import API, JAVA, PROFILES, endpoints, first_use, prepare_api, run_jmh
from benchmark_inputs import ORIGINAL, ROOT, consumer, inputs, verify_inputs
from benchmark_workload import dependencies, require_same, workload
from benchmark_forks import CLASSES as BASE_CLASSES, OPERATIONS as BUDGETS, merge_forks, validate_entry
from benchmark_matrix import ENGINES, RECEIVERS, arities
from benchmark_misses import MISS_TARGETS, install_misses, verify_miss_controls, verify_misses

# Protocol 3 pairs direct dispatch with every target. Protocol 4 balances standard JVM pairs.
STARTUP_PROTOCOL = 4
# Only misses changed in protocol 5. Preserve the four original cases independently of the live fixture.
MISSES_PROTOCOL = 5
# Protocol 6 expands only the independent cold-start study. Keep the integrated matrix replayable.
COLD_STUDY_PROTOCOL = 6
# Cache protocol 8 adds an independent receiver-order receipt. Shards retain protocol 7's caller probe.
CACHE_ORDER_PROTOCOL = 8
CACHE_PAIR_PREFIX = f"cache-v{CACHE_ORDER_PROTOCOL}-"
ORIGINAL_MISS_CASES = ("jdk-1", "jdk-16", "kotlin-1", "kotlin-16")
SIDES = ("before", "after")
CLASSES = {**BASE_CLASSES, "handles": "perf.PrivateHandles", "heterogeneous": "perf.Heterogeneous",
           "bodies": "perf.BodyCalls",
           "borrowed": "perf.Borrowed", "arity": "perf.ArgumentCount", typed.SUITE: typed.MAIN,
           "generic": "perf.CallableFeatures", "cache": "perf.Receivers", "misses": "perf.ClassMisses"}
SELECTIONS = {
    typed.SUITE: {typed.SUITE: tuple(typed.CASES)},
    "startup": dict.fromkeys(("api", "dispatch"), ()),
    "lookup": dict.fromkeys(("api", "dispatch"), ("findAndInvoke",)),
    "defaults": dict.fromkeys(("api", "dispatch"), ("invokeDefault",)),
    "focus": dict.fromkeys(("api", "dispatch"), ("findAndInvoke", "invokeDefault", "read")),
    "construction": {"api": ("construct", "findAndConstruct", "invoke")},
}
CACHE_SHARDS = {f"cache-{count}" for count in RECEIVERS}
for count in RECEIVERS:
    SELECTIONS[f"cache-{count}"] = {"cache": tuple(f"invokePair-{count}-{t}" for t in (1, 4, 16))}
MATRICES = {"handles": None, "generic": "calls", "cache": "receivers", "misses": None}
ADDED_SOURCES = {"cache": ("receivers",), "generic": ("calls", "callsFull", "callsLite"), "misses": ("misses",)}
CACHE_CASES = {f"invokePair-{count}-{threads}": dict(count=count, threads=threads)
               for count in RECEIVERS for threads in (1, 4, 16)}
MISS_CASES = {f"{target}-{threads}": dict(threads=threads)
              for target in MISS_TARGETS for threads in (1, 16)}
LOOKUP_CASES = {f"findAndInvoke-{count}": dict(count=count, threads=1) for count in (1, 2, 32, 128, 256, 512, 1024)}
BORROWED_SHARDS = {
    "small": tuple(f"arity{n}" for n in range(6)),
    "large": tuple(f"arity{n}" for n in range(6, 11)),
    "bounds": tuple(name + suffix for name in ("bounded", "nullable", "nullBound") for suffix in ("", "More")),
    "conversion": ("exactLong", "exactLongMore", "widen", "widenMore", "vararg", "varargMore"),
}
BORROWED_CASES = {f"invoke-{name}": dict(count=name, threads=1)
                  for group in BORROWED_SHARDS.values() for name in group}
CALL_SHARDS = {
    "borrowed": BORROWED_SHARDS,
    # Keep both sides of the three-slot threshold and the two controls on one host.
    "arity": {"boundary": ("0", "1", "2", "3", "4", "10"), "middle": ("5", "6", "7", "8", "9")},
    "bodies": {source: tuple(source + case for case in ("Ctor4", "Ctor10", "Default3", "Checked3"))
               for source in ("java", "kotlin")},
}
ARITY_CASES = {f"invoke-{n}": dict(count=n, threads=1) for n in range(11)}
BODY_CASES = {f"invoke-{name}": dict(count=name, threads=1)
              for group in CALL_SHARDS["bodies"].values() for name in group}
CASES = {**CACHE_CASES, **MISS_CASES, **LOOKUP_CASES, **BORROWED_CASES, **ARITY_CASES, **BODY_CASES, **typed.CASES}
OPERATIONS = {**BUDGETS, typed.SUITE: tuple(typed.CASES), "handles": ("findFunction", "findProperty", "invoke", "read"),
              "heterogeneous": tuple(LOOKUP_CASES), "borrowed": tuple(BORROWED_CASES), "arity": tuple(ARITY_CASES),
              "bodies": tuple(BODY_CASES),
              "generic": ("generic",), "cache": tuple(CACHE_CASES), "misses": tuple(MISS_CASES)}


# Keep the recorded order of the original diagnostic schedules for exact replay.
for suite in ("generic", "handles", "misses"):
    SELECTIONS[suite] = {suite: tuple(sorted(OPERATIONS[suite]))}


def engines(suite, selection=None):
    if suite == typed.SUITE:
        return typed.ENGINES
    if suite in CALL_SHARDS:
        return ("full", "lite", "reflekt", "reflektLite")
    if suite == "handles" or (suite == "cache" and selection in CACHE_SHARDS):
        return API
    if suite == "misses":
        return ("full", "reflektFull", "lite", "reflektLite")
    return ENGINES if suite in MATRICES else API


def measure_callers(suite, selection):
    return suite == "handles" and selection == suite or suite == "cache" and selection in CACHE_SHARDS


def collection_protocol(suite, selection, caller_probe=None):
    if caller_probe is None:
        caller_probe = measure_callers(suite, selection)
    return callers.PROTOCOL if caller_probe and suite != "cache" else current_protocol(suite, selection)


def current_protocol(suite, selection=None):
    if suite == "cache":
        return CACHE_ORDER_PROTOCOL
    if selection == "startup":
        return COLD_STUDY_PROTOCOL
    return MISSES_PROTOCOL if suite == "misses" else STARTUP_PROTOCOL


def methods_for(suite, selection, protocol=None):
    if suite == "misses" and selection in (None, "misses") and protocol in (2, 3, 4):
        return ORIGINAL_MISS_CASES
    if suite == "heterogeneous" or suite in CALL_SHARDS:
        names = OPERATIONS[suite] if selection is None else selection
        if not names or len(set(names)) != len(names) or not set(names) <= set(OPERATIONS[suite]):
            raise ValueError(f"Unexpected cases for {suite}: {names}")
        return names
    return SELECTIONS[selection][suite] if selection else sorted(OPERATIONS[suite])


def paired_settings(profile, selection, suite=None, protocol=STARTUP_PROTOCOL):
    settings = PROFILES[profile]
    if selection == "startup":
        return (0, 0, 0, "0s", settings[-1])
    if profile != "standard":
        return settings
    # Bimodal dispatch and scalar replacement need more independent JIT decisions.
    if suite in CALL_SHARDS or suite in ("heterogeneous", typed.SUITE) or selection in ("lookup", "defaults"):
        return (12, *settings[1:])
    if protocol < 4:
        return settings
    if selection in CACHE_SHARDS or selection in ("focus", "construction"):
        return (12, *settings[1:])
    return (4, *settings[1:])


def schedule(suite, profile, startup_protocol=None, *, selection=None):
    """Shuffle conditions inside rounds but alternate which side runs first for each condition."""
    rng = random.Random(42)
    if startup_protocol is None:
        startup_protocol = current_protocol(suite, selection)
    matrix = startup_protocol == callers.PROTOCOL and measure_callers(suite, selection)
    if (type(startup_protocol) is not int or not (matrix or 1 <= startup_protocol <= STARTUP_PROTOCOL
                                                  or startup_protocol == current_protocol(suite, selection))
            or selection == "startup" and (startup_protocol == MISSES_PROTOCOL or suite not in SELECTIONS["startup"])
            or suite == "misses" and startup_protocol == 1):
        raise ValueError(f"Unknown startup protocol {startup_protocol!r}")
    if suite == typed.SUITE and (selection != typed.SUITE or startup_protocol < 4):
        raise ValueError("Typed invocation requires a standalone balanced selection")
    if suite == "cache" and selection and startup_protocol < 4:
        raise ValueError("Cache acceptance requires balanced pairs")
    forks, _, _, _, starts = paired_settings(profile, selection, suite, startup_protocol)
    choices = engines(suite, selection)
    if (selection and selection != "startup") or suite in MATRICES or suite in CALL_SHARDS or suite == "heterogeneous":
        starts = 0
    elif startup_protocol >= 2 and profile == "standard":
        starts = 480 if startup_protocol == COLD_STUDY_PROTOCOL else 120

    def rounds(names, count):
        cases = list(enumerate(names))
        shared_control = startup_protocol >= 3 and "direct" in names
        for i in range(count):
            # Keep each unchanged control near its target, with the same revision order.
            order = []
            rng.shuffle(cases)
            for j, name in cases:
                # Direct is shared across methods. Reverse the entire cohort between successive JVM pairs.
                first = SIDES[i % 2 if shared_control else (i + j) % 2]
                for engine in rng.sample(choices, len(choices)):
                    order.append([engine, name, first])
            yield order
    methods = methods_for(suite, selection, startup_protocol)
    return dict(cold=list(rounds(["firstUse"], starts)), warm=list(rounds(methods, forks)))


def install_cumulative(projects, suite, info):
    """Backport only missing workload sources to the temporary copy of the pre-split baseline."""
    if (suite not in ADDED_SOURCES or info["before"]["revision"] != ORIGINAL
            or "runtime" not in info["before"]["published"] or "reflekt-core" not in info["after"]["published"]):
        raise ValueError(f"Cumulative matrices require the original {ORIGINAL} and a post-split candidate")
    shared = "dispatch" if suite == "cache" else "api"
    original = require_same({key: workload(project, shared) for key, project in projects.items()})
    before, after = [projects[key] / "api-benchmarks" for key in SIDES]
    variants = ADDED_SOURCES[suite]
    for name in variants:
        if (before / "src" / name).exists() or not (after / "src" / name).is_dir():
            raise ValueError(f"Expected new workload source set {name} only on the candidate")
    if suite != "misses":
        for name in variants:
            shutil.copytree(after / "src" / name, before / "src" / name)
        sources = 'listOf("receivers")' if suite == "cache" else 'listOf("calls", if (lite) "callsLite" else "callsFull")'
        with (before / "build.gradle.kts").open("a") as script:
            script.write(f'\nfor (variant in {sources}) {{\n'
                         '    kotlin.sourceSets.main { kotlin.srcDir("src/$variant/kotlin") }\n'
                         '    sourceSets.main { java.srcDir("src/$variant/java") }\n'
                         '}\n')
    return dict(original=original["sha256"], sourceSets=list(variants), sourceRevision=info["after"]["revision"])


def matrix_bytecode(classpath, suite, engine, *, legacy=False):
    """Pin the JMH harness for every engine and the Kotlin workload for unchanged Full/Lite controls."""
    target = CLASSES[suite].split(".")[-1]
    required = {f"perf/{target}.class"} | {
        f"perf/jmh_generated/{target}_{op.partition('-')[0]}_jmhTest.class" for op in OPERATIONS[suite]}
    if suite == "api":
        required.add("perf/FirstUse.class")
    if suite == typed.SUITE:
        required.update(("perf/ApiKt.class", "perf/TypedRoute.class", "perf/AllocationProbe.class", "perf/TypedReceiversKt.class",
                         "perf/Sample.class", *(f"perf/TypedSample{i}.class" for i in range(1, 32))))
    if suite == "borrowed":
        required.update(("perf/BorrowedTarget.class", "perf/AllocationProbe.class"))
    if suite == "arity":
        required.update(("perf/Methods.class", "perf/ArityProbe.class", "perf/AllocationProbe.class"))
    if suite == "bodies":
        required.update(("perf/Four.class", "perf/Ten.class", "perf/AllocationProbe.class"))
    digest = hashlib.sha256()
    with ZipFile(classpath.partition(os.pathsep)[0]) as jar:
        missing = required.difference(jar.namelist())
        if missing:
            raise ValueError(f"{engine} missing matrix bytecode {sorted(missing)}")
        for name in sorted(jar.namelist()):
            if not name.startswith("perf/") or not name.endswith(".class"):
                continue
            if engine.startswith("reflekt"):
                if name not in required and not name.startswith((f"perf/{target}.", f"perf/{target}$", f"perf/jmh_generated/{target}_")):
                    continue
            elif suite not in CALL_SHARDS and suite != typed.SUITE and name in ("perf/AllocationProbe.class", "perf/DispatchAllocationProbe.class"):
                continue
            elif name == "perf/Workload.class" and suite in MATRICES:
                # The separate matrices do not call Workload.
                continue
            code = jar.read(name)
            if legacy and name == "perf/Workload.class":
                # Only checkHandles changed when Lite moved packages. Match this one CONSTANT_Utf8
                # in the pre-split jar, retaining every instruction and all other constants.
                code = code.replace(b"\x01\x00\x11io.heapy.reflekt.", b"\x01\x00\x16io.heapy.reflekt.lite.", 1)
            digest.update(name.encode() + b"\0" + hashlib.sha256(code).digest())
    return digest.hexdigest()


def install_handles(project, source):
    # Install exactly the same probe into both temporary consumers, including older checkouts.
    target = project / "api-benchmarks/src"
    for variant in ("main", "full", "lite"):
        inputs = source / variant
        if not inputs.is_dir() or not any(inputs.rglob("*.kt")):
            raise ValueError(f"Missing private handle sources for {variant}")
        if any((target / variant / f.relative_to(inputs)).exists() for f in inputs.rglob("*") if f.is_file()):
            raise ValueError("Refusing to overwrite an existing handle workload")
    for variant in ("main", "full", "lite"):
        shutil.copytree(source / variant, target / variant, dirs_exist_ok=True)


def check_handles(classpath, engine, folder):
    result = subprocess.run([*JAVA, "-cp", classpath, "perf.PrivateHandles", engine], text=True,
                            capture_output=True, timeout=60)
    (folder / f"{engine}.handles.txt").write_text(result.stdout + result.stderr)
    if result.returncode or result.stdout.splitlines() != [f"verified {engine}"]:
        raise ValueError(f"Invalid access, dispatch or result for {engine} in {folder}")


def prepare(projects, folders, suite, info, *, cumulative=False, selection=None):
    if suite == typed.SUITE:
        typed.install(projects, info)
    if suite == "handles":
        if cumulative:
            raise ValueError("Private handles need two post-split runtimes")
        for project in projects.values():
            install_handles(project, projects["after"] / "api-benchmarks/src/handles")
    if suite in MATRICES and not cumulative and info["before"]["revision"] == ORIGINAL:
        raise ValueError(f"{suite} was absent from the pre-split baseline, pass --cumulative to backport the fixture")
    provenance = install_cumulative(projects, suite, info) if cumulative else None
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
            install_misses(project, projects["after"] / "api-benchmarks/src/misses")
    work = require_same({key: workload(project, suite) for key, project in projects.items()})
    if cumulative:
        work["cumulative"] = dict(provenance, bytecode={})
    paths, artifacts = {key: {} for key in projects}, {key: {} for key in projects}
    for key, project in projects.items():
        folders[key].mkdir(parents=True, exist_ok=True)
        for engine in engines(suite, selection):
            paths[key][engine], artifacts[key][engine] = prepare_api(
                project, engine, dispatch=suite in ("dispatch", "cache"), output=folders[key],
                matrix=MATRICES.get(suite), published=info[key]["published"], allow_legacy=key == "before")
            if suite == typed.SUITE:
                typed.check(paths[key][engine], folders[key], key, engine)
            if suite == "handles":
                check_handles(paths[key][engine], engine, folders[key])
            if suite == "misses":
                verify_misses(paths[key][engine], engine, folders[key], legacy=cumulative and key == "before")
    for engine in engines(suite, selection):
        require_same({key: dependencies(work, data[engine], info[key]) for key, data in artifacts.items()})
        if cumulative:
            work["cumulative"]["bytecode"][engine] = require_same(
                {key: matrix_bytecode(paths[key][engine], suite, engine) for key in projects})
        elif suite == "misses":
            verify_miss_controls({key: data[engine]["classpath"] for key, data in artifacts.items()})
        else:
            digest = require_same({key: matrix_bytecode(paths[key][engine], suite, engine,
                                                       legacy="runtime" in info[key]["published"])
                                   for key in projects})
            if suite == typed.SUITE:
                work.setdefault("bytecode", {})[engine] = digest
    return work, paths, artifacts


def aggregate(folder, engine, suite, name, profile, selection=None, protocol=STARTUP_PROTOCOL):
    benchmark = f"{CLASSES[suite]}.{name.partition('-')[0]}"
    return merge_forks(folder, engine, name, benchmark, paired_settings(profile, selection, suite, protocol), **CASES.get(name, {}))


def write(target, data):
    target.write_text(json.dumps(data, indent=2, allow_nan=False) + "\n")


def receiver_counts(selection):
    return (int(selection.removeprefix("cache-")),) if selection in CACHE_SHARDS else RECEIVERS


def verify_cache(folder, data, selection):
    protocol = data.get("startupProtocol", 1)
    if str(data.get("runtimePair", "")).startswith(CACHE_PAIR_PREFIX) != (protocol == CACHE_ORDER_PROTOCOL):
        raise ValueError("Receiver order protocol conflicts with the runtime pair")
    if protocol == CACHE_ORDER_PROTOCOL:
        if (type(protocol) is not int or data.get("suite") != "cache" or type(data.get("classpathProtocol")) is not int
                or data.get("classpathProtocol") != callers.CLASSPATH_PROTOCOL):
            raise ValueError("Unverified receiver order workload")
        receiver_order.verify(folder, data.get("receiverOrder"), data["artifacts"],
                              engines("cache", selection), receiver_counts(selection))
    elif "receiverOrder" in data or any(folder.rglob("*.order")):
        raise ValueError("Unexpected receiver order evidence for a legacy protocol")


def collect(paths, folders, reports, suite, profile, audit, *, selection=None, runner=None, caller_probe=False):
    runner = runner or run_jmh
    protocol = collection_protocol(suite, selection, caller_probe)
    plan = schedule(suite, profile, protocol, selection=selection)
    run = paired_settings(profile, selection, suite, protocol)
    observations = {}
    if profile == "standard" and plan["cold"]:
        audit = paired_startup.PREFIX + audit
        observations = {side: [] for side in SIDES}
    if protocol == CACHE_ORDER_PROTOCOL:
        if caller_probe != measure_callers(suite, selection):
            raise ValueError("Cache shards require caller allocation counters")
        # Also bind the protocol to each raw MX header. Removing receipts cannot turn these into v7 trials.
        audit = CACHE_PAIR_PREFIX + audit
        for side in SIDES:
            reports[side]["receiverOrder"] = receiver_order.capture(
                folders[side], paths[side], reports[side]["artifacts"], receiver_counts(selection))
    if caller_probe:
        callers.prepare(paths, folders, reports, suite, profile)
    settings = (1, *run[1:])
    for report in reports.values():
        if suite == typed.SUITE:
            report["caller"] = typed.settings(profile)
        report.update(runtimePair=audit, schedule=plan, startupProtocol=protocol,
                      settings=(*run[:-1], len(plan["cold"])),
                      cold={engine: [] for engine in engines(suite, selection)}, warm={})
    for phase, rounds in plan.items():
        for i, current in enumerate(rounds):
            for engine, name, first in current:
                order = SIDES if first == "before" else SIDES[::-1]
                for key in order:
                    cp = paths[key][engine]
                    if phase == "cold":
                        main = "perf.FirstUse" if suite == "api" else CLASSES[suite]
                        rows = observations.get(key)
                        reports[key]["cold"][engine].append(first_use(cp, main, observations=rows))
                        if rows is not None:
                            rows[-1]["case"] = engine
                    else:
                        destination = folders[key] / "forks" / str(i)
                        destination.mkdir(parents=True, exist_ok=True)
                        benchmark = f"{CLASSES[suite]}.{name.partition('-')[0]}"
                        case = CASES.get(name, {})
                        entry, = runner(cp, benchmark, destination / f"{engine}-{name}.json", settings, **case)
                        validate_entry(entry, benchmark, settings, **case)
                # Keep each pair contiguous, reversing revision order for the caller probe.
                if caller_probe:
                    for key in reversed(order):
                        callers.measure(paths[key][engine], folders[key], reports[key], key, engine, name, i, profile)
                elif suite == typed.SUITE:
                    for key in reversed(order):
                        typed.measure_mx(paths[key][engine], folders[key], i, key, engine, name, profile)
    if observations:
        paired_startup.save(folders, paths, reports, observations)
    for key, folder in folders.items():
        for engine in engines(suite, selection):
            methods = methods_for(suite, selection, protocol)
            combined = {name: aggregate(folder, engine, suite, name, profile, selection, protocol) for name in methods}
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
    parser.add_argument("--check", action="store_true", help="Verify --typed-invoke setup without running timings or MX")
    parser.add_argument("--cumulative", action="store_true",
                        help="Backport the selected --cache, --generic or --misses fixture to the original b3 baseline")
    group = parser.add_mutually_exclusive_group()
    for selection in SELECTIONS:
        group.add_argument(f"--{selection}", action="store_const", const=selection, dest="selection")
    for suite in MATRICES.keys() - SELECTIONS.keys():
        group.add_argument(f"--{suite}", action="store_const", const=suite, dest="suite")
    args = parser.parse_args()
    if args.check and args.selection != typed.SUITE:
        parser.error("--check requires --typed-invoke")
    if args.cumulative and (args.suite or args.selection) not in ADDED_SOURCES and args.selection not in CACHE_SHARDS:
        parser.error("--cumulative requires cache, a cache shard, generic or misses")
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
            work, paths, artifacts = prepare(projects, folders, suite, info, cumulative=args.cumulative, selection=args.selection)
            reports = {key: dict(**info[key], **env, suite=suite, workload=work, artifacts=artifacts[key])
                       for key in roots}
            prepared[suite] = paths, folders, reports
        for suite, arguments in prepared.items():
            for key, root in roots.items():
                verify_inputs(info[key], root)
            if args.check:
                return
            collect(*arguments, suite, args.profile, audit, selection=args.selection,
                    caller_probe=measure_callers(suite, args.selection))
    for key, root in roots.items():
        verify_inputs(info[key], root)
    if args.suite or (args.selection and args.selection != "startup"):
        summarize_pair(args.output, args.profile, info, args.suite or args.selection, cumulative=args.cumulative)
    if args.selection:
        from compare_budgets import compare
        details = "" if args.selection == "startup" else "\n" + (args.output / "summary.md").read_text()
        compare(args.output, info["before"]["revision"], info["after"]["revision"], args.profile,
                selection=args.selection, details=details, require_cold_evidence=True)


def summarize_pair(output, profile, info, suite, *, cumulative=False):
    (output / "summary.md").write_text(pair_summary(output, profile, info, suite, cumulative=cumulative))


def pair_summary(output, profile, info, suite, *, cumulative=False):
    from compare_budgets import margin
    matrix = "cache" if suite in CACHE_SHARDS else suite
    protocol = STARTUP_PROTOCOL
    if matrix == "cache":
        protocols = {}
        for side in SIDES:
            folder = output / side / matrix
            data = json.loads((folder / "measurements.json").read_text())
            verify_cache(folder, data, suite)
            protocols[side] = data.get("startupProtocol", 1)
        protocol = require_same(protocols)
        rounds = schedule("cache", profile, protocol, selection=suite if suite in CACHE_SHARDS else None)
        for side in SIDES:
            folders = {f.name for f in (output / side / matrix / "forks").iterdir() if f.is_dir()}
            if folders != set(map(str, range(len(rounds["warm"])))):
                raise ValueError("Unexpected number of cache forks")
    title = {typed.SUITE: "typed invocation of indexed members", "handles": "private member lookup and invocation",
             "generic": "generic metadata reads", "cache": "calls with two arguments across receivers",
             "misses": "constructor lookups on unindexed classes",
             "construction": "constructor lookup, construction and invocation",
             "lookup": "member lookup and invocation", "defaults": "named default calls",
             "focus": "member lookup, default arguments and property reads"}[matrix]
    controls = "Full as the unchanged control" if suite == typed.SUITE else "Full and Lite as unchanged controls"
    lines = [f"# Paired {title}", "",
             f"{profile} • {info['before']['revision']} → {info['after']['revision']}", "",
             "Intervals show the mean paired change after minus before, across fresh JVM forks. "
             f"Use {controls}. Only standard runs support comparisons.", ""]
    if cumulative:
        lines += ["Cumulative comparison with the pre-split baseline. Both revisions use the candidate’s "
                  f"previously absent {', '.join(ADDED_SOURCES[matrix])} sources. Changes include the compiler, "
                  "runtime and adapters. This comparison cannot isolate a single optimization.", ""]
    if suite == "misses" and cumulative:
        lines += ["All receivers miss the index. The old runtime falls back to Full inside the monolith. "
                  "The candidate loads a separate Full provider. Both Lite bridges return native Lite mirrors.", ""]
    elif suite == "misses":
        lines += ["Each call converts a dynamic class and counts its constructors. "
                  "The cases cover bootstrap, platform and application class loaders. "
                  "reflektFull invokes the Full provider and reflektLite returns a native Lite mirror.", ""]
    workloads = ([(work, name) for work, names in SELECTIONS[suite].items() for name in names] if suite in SELECTIONS
                 else [(suite, name) for name in OPERATIONS[suite]])
    for work, name in workloads:
        if suite in SELECTIONS and name not in CASES:
            lines.extend([f"## {work} · {name}", ""])
        case = CASES.get(name)
        if suite == "misses":
            threads = case["threads"]
            lines.extend([f"## {name.partition('-')[0]}, {threads} thread{'s' if threads > 1 else ''}", ""])
        elif case is not None:
            lines.extend([f"## {case['count']} receivers, {case['threads']} threads", ""])
        lines.extend(["| Engine | Before ns/op | After ns/op | Δ 95% ns/op | Before B/op | After B/op |",
                      "| --- | ---: | ---: | ---: | ---: | ---: |"])
        for engine in engines(work, suite):
            before, after = [aggregate(output / side / work, engine, work, name, profile, suite, protocol) for side in SIDES]
            a, b = [list(map(mean, x["primaryMetric"]["rawData"])) for x in (before, after)]
            x, y = [m["secondaryMetrics"]["gc.alloc.rate.norm"]["score"] for m in (before, after)]
            interval = "n/a"
            if profile == "standard":
                low, high = margin(a, b, 1, paired=True)
                interval = f"[{low:.2f}, {high:.2f}]"
            lines.append(f"| {engine} | {mean(a):.2f} | {mean(b):.2f} | {interval} | {x:.2f} | {y:.2f} |")
        lines.append("")
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    main()
