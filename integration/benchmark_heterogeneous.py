"""Compare typed member lookup across 1–1024 runtime classes and a deliberate two-class slot collision."""
import argparse
from contextlib import ExitStack
from copy import deepcopy
from functools import partial
import os
from pathlib import Path
import platform
import re
import shutil
from statistics import mean
import subprocess
from uuid import uuid4

from benchmark import API, JAVA, PROFILES, check_dependencies, endpoints, prepare_api, run_jmh
from benchmark_classvalue import build_classvalue, verify_strategy, verify_variant
from benchmark_inputs import ROOT, consumer, fingerprint, inputs, resolved_jars, verified_sizes, verify_inputs
from benchmark_runtime_pair import (LOOKUP_CASES, ORIGINAL, SIDES, aggregate, collect, matrix_bytecode,
                                    methods_for, write)
from benchmark_workload import dependencies, require_same, workload

SUITE = "heterogeneous"
COUNTS = tuple(case["count"] for case in LOOKUP_CASES.values())
SHARDS = {"small": tuple(n for n in COUNTS if n <= 128), "large": tuple(n for n in COUNTS if n > 128)}


def install(projects, info):
    if "reflekt-core" not in info["after"]["published"]:
        raise ValueError("Expected a candidate with a separate core")
    before = projects.get("before")
    if before and (info["before"]["revision"] != ORIGINAL or "runtime" not in info["before"]["published"]):
        raise ValueError("The cumulative comparison requires the pre-split architecture baseline")
    source = projects["after"] / "api-benchmarks/src/heterogeneous/java/perf/Heterogeneous.java"
    if before:
        require_same({key: workload(project, "dispatch") for key, project in projects.items()})
    for project in projects.values():
        folder = project / "api-benchmarks/src/dispatch"
        target = folder / "java/perf/Heterogeneous.java"
        if target.exists() or any((folder / "kotlin/perf").glob("Handler*.kt")):
            raise ValueError("Refusing to overwrite an existing heterogeneous workload")
        shutil.copyfile(source, target)
        endpoints(project, max(COUNTS))
    generated = {key: workload(project, "dispatch") for key, project in projects.items()}
    return require_same(generated) if before else generated["after"]


def use_classvalue(paths, artifacts, info, jar):
    """Reuse the candidate's application, plugins, and dependency graph. Replace only the core JAR."""
    before = info["before"] = deepcopy(info["after"])
    before["variant"] = "classvalue"
    before["published"]["reflekt-core"] = fingerprint(jar)
    paths["before"] = {}
    artifacts["before"] = deepcopy(artifacts["after"])
    for engine in API:
        classpath = paths["after"][engine].split(os.pathsep)
        if engine.startswith("reflekt"):
            current, = [path for path in classpath if Path(path).name == jar.name]
            verify_variant(current, jar)
            classpath[classpath.index(current)] = str(jar)
        paths["before"][engine] = os.pathsep.join(classpath)
        entries = resolved_jars(paths["before"][engine])
        artifacts["before"][engine].update(classpath=entries, jars=verified_sizes(entries, before["published"]))


def index_kind(key, engine, info):
    if not engine.startswith("reflekt") or key == "before" and "runtime" in info[key]["published"]:
        return "absent"
    return "local" if key == "after" else "classvalue"


def sample_environment(sample):
    if sample.exists():
        raise ValueError(f"Stale slot report at {sample}")
    return dict(os.environ, REFLEKT_SLOT_SAMPLE=str(sample.resolve()))


def read_sample(sample, count, expected):
    line = re.fullmatch(rf"classes={count} slots=(\d+) index={expected}\n",
                        sample.read_text() if sample.is_file() else "")
    if not line or not 1 <= int(line[1]) <= min(count, 128) or count == 2 and int(line[1]) != 1:
        raise ValueError(f"Unverified class count, collision or index in {sample}")
    return int(line[1])


def recorded_trial(owners, cp, benchmark, target, settings, *, count, threads):
    sample = target.with_suffix(".slots")
    result = run_jmh(cp, benchmark, target, settings, count=count, threads=threads, env=sample_environment(sample))
    read_sample(sample, count, owners[cp])
    return result


def verify_setup(classpath, count, engine, expected, folder):
    sample = folder / f"{engine}-{count}.setup.slots"
    process = subprocess.run([*JAVA, "-cp", classpath, "perf.Heterogeneous", str(count)],
                             capture_output=True, text=True, timeout=180, env=sample_environment(sample))
    (folder / f"{engine}-{count}.setup.txt").write_text(process.stdout + process.stderr)
    if process.returncode or not sample.is_file() or process.stdout != sample.read_text():
        raise ValueError(f"Unverified {engine} class count, collision or index with {count} classes in {folder}")
    read_sample(sample, count, expected)


def verify_route(classpath, engine, folder):
    code = subprocess.check_output(["javap", "-c", "-p", "-classpath", classpath,
                                    "perf.Heterogeneous", "perf.Route",
                                    "perf.jmh_generated.Heterogeneous_findAndInvoke_jmhTest"], text=True)
    (folder / f"{engine}.lookup.txt").write_text(code)
    benchmark = code.partition("public int findAndInvoke();")[2].partition("\n\n")[0]
    lookup = code.partition("public final int findAndInvoke(int);")[2].partition("\n\n")[0]
    marker = {"reflektLite": ".liteSingleMember:", "full": "kotlin/reflect/KClass.getMembers:",
              "lite": "kotlinx/reflect/lite/KClass.getMembers:"}.get(engine, ".indexedMemberTarget:")
    if benchmark.count("perf/Route.findAndInvoke:") != 1 or marker not in lookup or "KCallable.call:" not in lookup:
        raise ValueError(f"Expected a fresh member lookup in {engine}")
    # Equal harnesses can both have lost a hook. The untimed main calls setup and record explicitly.
    init = code.partition("Heterogeneous_jmhType _jmh_tryInit_")[2].partition("\n\n")[0]
    trial = code.partition(" findAndInvoke_AverageTime(")[2].partition("\n\n")[0]
    iterations, _, done = trial.partition("InfraControl.isLastIteration:")
    if ("Heterogeneous_jmhType.setup:" not in init or "Heterogeneous_jmhType.findAndInvoke:" not in iterations or
            ".record:" in iterations or "Heterogeneous_jmhType.record:" not in done):
        raise ValueError(f"Expected setup and recording at trial boundaries in {engine}")


def verify_pair(paths, artifacts, folders, info, work, selection):
    owners = {}
    cumulative = "runtime" in info["before"]["published"]
    verify_strategy(paths["after"]["reflekt"], folders["after"], local=True)
    if not cumulative:
        verify_strategy(paths["before"]["reflekt"], folders["before"], local=False)
    work["bytecode"] = {}
    for engine in API:
        for key in SIDES:
            check_dependencies(engine, artifacts[key][engine]["jars"], allow_legacy=cumulative and key == "before")
        require_same({key: dependencies(work, artifacts[key][engine], info[key]) for key in SIDES})
        work["bytecode"][engine] = require_same({
            key: matrix_bytecode(paths[key][engine], SUITE, engine, legacy=cumulative and key == "before")
            for key in SIDES})
        if not cumulative:
            require_same({key: [entry for entry in artifacts[key][engine]["classpath"]
                                if not entry["name"].startswith("reflekt-core-")] for key in SIDES})
        for key in SIDES:
            cp = paths[key][engine]
            expected = index_kind(key, engine, info)
            if owners.setdefault(cp, expected) != expected:
                raise ValueError("Both strategies resolved the same runtime")
            verify_route(cp, engine, folders[key])
            for name in selection:
                verify_setup(cp, LOOKUP_CASES[name]["count"], engine, expected, folders[key])
    return owners


def verify_files(roots, info, paths, artifacts):
    for key, root in roots.items():
        verify_inputs(info[key], root)
    for key in SIDES:
        for engine in API:
            if resolved_jars(paths[key][engine]) != artifacts[key][engine]["classpath"]:
                raise ValueError(f"Runtime classpath changed for {key} {engine}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    sizes = parser.add_mutually_exclusive_group()
    sizes.add_argument("--counts", nargs="+", type=int, choices=COUNTS, default=COUNTS)
    sizes.add_argument("--shard", choices=SHARDS)
    parser.add_argument("--check", action="store_true", help="Run the untimed correctness checks only")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--baseline", type=Path, help="Checkout of the pre-split b3 architecture")
    group.add_argument("--classvalue", action="store_true", help="Compare the same core without its 128 local slots")
    args = parser.parse_args()
    counts = SHARDS.get(args.shard, args.counts)
    selection = methods_for(SUITE, tuple(f"findAndInvoke-{n}" for n in counts))
    roots = {"after": ROOT}
    if args.baseline:
        roots["before"] = args.baseline.resolve()
    info = {key: inputs(root) for key, root in roots.items()}
    if any(item["dirty"] for item in info.values()):
        raise ValueError("A paired runtime audit requires clean checkouts")
    output = args.output.resolve()
    folders = {key: output / key / SUITE for key in SIDES}
    for folder in folders.values():
        folder.mkdir(parents=True, exist_ok=False)
    with ExitStack() as stack:
        projects = {key: stack.enter_context(consumer("heterogeneous-", root)) for key, root in roots.items()}
        work = install(projects, info)
        paths = {key: {} for key in roots}
        artifacts = {key: {} for key in roots}
        for key, project in projects.items():
            for engine in API:
                paths[key][engine], artifacts[key][engine] = prepare_api(
                    project, engine, dispatch=True, output=folders[key], published=info[key]["published"],
                    allow_legacy=key == "before")
        if args.classvalue:
            use_classvalue(paths, artifacts, info, build_classvalue(output / "variant"))
        owners = verify_pair(paths, artifacts, folders, info, work, selection)
        verify_files(roots, info, paths, artifacts)
        write(output / "inputs.json", dict(inputs=info, workload=work, cases=selection))
        if args.check:
            return
        env = dict(java=subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
                   platform=f"{platform.system()} {platform.machine()}", profile=args.profile)
        reports = {key: dict(**info[key], **env, suite=SUITE, workload=work, artifacts=artifacts[key])
                   for key in SIDES}
        collect(paths, folders, reports, SUITE, args.profile, uuid4().hex, selection=selection,
                runner=partial(recorded_trial, owners))
        verify_files(roots, info, paths, artifacts)
    summarize(output, info, selection, args.profile)


def summarize(output, info, selection, profile):
    from compare_budgets import margin
    base = info["before"].get("variant", info["before"]["revision"])
    lines = ["# Paired member lookup across runtime classes", "",
             f"{profile} • {base} → {info['after']['revision']}", "",
             "Every row rotates through distinct classes. The two-class case selects colliding slots in each JVM. "
             "Only reflekt and reflektFull call indexedEntry for every lookup. The transformed Lite route caches "
             "its adapter during setup. Full and Lite are unchanged controls.", "",
             "Slots show the range of distinct hash buckets across forks, projected for engines without local slots. "
             "Intervals use paired fork means for after minus before. Only standard runs support comparisons.", ""]
    for name in selection:
        count = LOOKUP_CASES[name]["count"]
        label = "class" if count == 1 else "classes"
        lines += [f"## {count} {label}", "",
                  "| Engine | Slots before → after | Before ns/op | After ns/op | Δ 95% ns/op | Before B/op | After B/op | Δ 95% B/op |",
                  "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
        for engine in API:
            data = [aggregate(output / key / SUITE, engine, SUITE, name, profile) for key in SIDES]
            ranges = []
            for key, entry in zip(SIDES, data):
                forks = output / key / SUITE / "forks"
                slots = [read_sample(forks / str(i) / f"{engine}-{name}.slots", count, index_kind(key, engine, info))
                         for i in range(entry["forks"])]
                ranges.append(f"{min(slots)}–{max(slots)}" if min(slots) != max(slots) else str(slots[0]))
            cells = [engine, " → ".join(ranges)]
            for metric in (lambda d: d["primaryMetric"], lambda d: d["secondaryMetrics"]["gc.alloc.rate.norm"]):
                a, b = [list(map(mean, metric(d)["rawData"])) for d in data]
                interval = "n/a"
                if profile == "standard":
                    low, high = margin(a, b, 1, paired=True)
                    interval = f"[{low:.3f}, {high:.3f}]"
                cells += [f"{mean(a):.3f}", f"{mean(b):.3f}", interval]
            lines.append("| " + " | ".join(cells) + " |")
        lines.append("")
    (output / "summary.md").write_text("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
