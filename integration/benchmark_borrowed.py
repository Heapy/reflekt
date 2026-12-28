"""Pair Java KCallable.call(Object[]) across arities, erased bounds, varargs and numeric widening."""
import argparse
from contextlib import ExitStack
from pathlib import Path
import platform
import re
import shutil
from statistics import mean
import subprocess

from allocation_samples import BATCHES, parse_batches
from benchmark import JAVA, PROFILES, prepare_api, run_jmh
from benchmark_forks import validate_entry
from benchmark_inputs import ROOT, consumer, fingerprint, inputs, resolved_jars, verify_inputs
from benchmark_runtime_pair import (BORROWED_SHARDS as SHARDS, ORIGINAL, SIDES, aggregate, engines, matrix_bytecode,
                                    paired_settings, schedule, write)
from benchmark_workload import dependencies, require_same, workload
from borrowed_checks import handle, unsupported, validate_setup, verify_failure_trace, verify_route, verify_route_code, verify_setup

SUITE = "borrowed"
ENGINES = engines(SUITE)
CASES = tuple(case for names in SHARDS.values() for case in names)
SOURCE = Path("api-benchmarks/src")


def install(projects, info):
    if (info["before"]["revision"] != ORIGINAL or "runtime" not in info["before"]["published"]
            or "reflekt-core" not in info["after"]["published"]):
        raise ValueError(f"Expected original {ORIGINAL} and a post-split candidate")
    work = require_same({key: workload(project, "api") for key, project in projects.items()})
    source = projects["after"] / SOURCE
    probe = source / "main/java/perf/AllocationProbe.java"
    work.update(probe=fingerprint(probe), variants={}, bytecode={})
    for key, project in projects.items():
        dest = project / SOURCE / "main"
        if any(dest.rglob("Borrowed*")):
            raise ValueError("Borrowed workload already present")
        if key == "before":
            shutil.copyfile(probe, dest / "java/perf/AllocationProbe.java")
        shutil.copyfile(source / "borrowed/kotlin/perf/BorrowedTarget.kt", dest / "kotlin/perf/BorrowedTarget.kt")
    return work


def install_route(projects, engine):
    driver = (projects["after"] / SOURCE / "borrowed/java/perf/Borrowed.java").read_text()
    if engine in ("lite", "reflektLite"):
        driver = driver.replace("import kotlin.reflect.KCallable;", "import kotlinx.reflect.lite.KCallable;")
    route = "mirror(type).members.single { it.name == name }"
    if engine == "reflekt":
        # Kotlin normally resolves a callable at .call. The measured caller is Java, so resolve once at setup.
        route = f"io.heapy.reflekt.resolution.indexedCallable({route})"
    lookup = f"package perf\n\ninternal fun borrowed(type: Class<BorrowedTarget>, name: String) =\n    {route}\n"
    for project in projects.values():
        dest = project / SOURCE / "main"
        (dest / "java/perf/Borrowed.java").write_text(driver)
        (dest / "kotlin/perf/BorrowedLookup.kt").write_text(lookup)
    shared = require_same({key: workload(project, "api") for key, project in projects.items()})
    if engine == "reflekt":
        # The pre-split artifact published this helper one package higher.
        before = projects["before"] / SOURCE / "main/kotlin/perf/BorrowedLookup.kt"
        before.write_text(lookup.replace(".resolution.indexedCallable(", ".indexedCallable("))
    return shared["sha256"]


def prepare(projects, info, folders, cases):
    work = install(projects, info)
    paths = {key: {} for key in SIDES}
    artifacts = {key: {} for key in SIDES}
    for engine in ENGINES:
        work["variants"][engine] = install_route(projects, engine)
        for key in SIDES:
            paths[key][engine], artifacts[key][engine] = prepare_api(
                projects[key], engine, output=folders[key], published=info[key]["published"], allow_legacy=key == "before")
            verify_route(paths[key][engine], engine, folders[key])
            verify_setup(paths[key][engine], key, engine, cases, folders[key])
        require_same({key: dependencies(work, artifacts[key][engine], info[key]) for key in SIDES})
        work["bytecode"][engine] = require_same({
            key: matrix_bytecode(paths[key][engine], SUITE, engine, legacy=key == "before") for key in SIDES})
    return work, paths, artifacts


def verify_files(roots, info, paths, artifacts):
    for key, root in roots.items():
        verify_inputs(info[key], root)
        for engine in ENGINES:
            if resolved_jars(paths[key][engine]) != artifacts[key][engine]["classpath"]:
                raise ValueError(f"Runtime classpath changed for {key} {engine}")


def trials(cases, profile):
    selection = tuple(f"invoke-{case}" for case in cases)
    for batch in schedule(SUITE, profile, selection=selection)["warm"]:
        round_ = []
        for engine, name, first in batch:
            case = name.removeprefix("invoke-")
            order = SIDES if first == "before" else reversed(SIDES)
            round_.append((engine, case, [key for key in order if not unsupported(key, engine, case)]))
        yield round_


def allocation(text, key, engine, case, profile):
    operation, owner, raw = text.split(maxsplit=2)
    count, _, batches = BATCHES[profile]
    sample = parse_batches(raw, batches)
    if operation != case or owner != handle(key, engine) or sample["operations"] != count:
        raise ValueError(f"Unexpected allocation trial for {key} {engine} {case}")
    return mean(sample["bytes"]) / count


def measure(paths, folders, plan, profile):
    settings = (1, *paired_settings(profile, None, SUITE)[1:])
    for i, batch in enumerate(plan):
        for engine, case, keys in batch:
            for key in keys:
                target = folders[key] / "forks" / str(i) / f"{engine}-invoke-{case}.json"
                target.parent.mkdir(parents=True, exist_ok=True)
                result, = run_jmh(paths[key][engine], "perf.Borrowed.invoke", target, settings, count=case)
                validate_entry(result, "perf.Borrowed.invoke", settings, count=case)
            # Keep each before/after pair contiguous in both harnesses. Reverse allocation order.
            for key in reversed(keys):
                target = folders[key] / "forks" / str(i) / f"{engine}-invoke-{case}.mx"
                raw = subprocess.check_output([*JAVA, "-cp", paths[key][engine], "perf.Borrowed", case,
                                               *map(str, BATCHES[profile])], timeout=180, text=True)
                target.write_text(raw)
                allocation(raw, key, engine, case, profile)


def samples(folder, key, engine, case, profile):
    name = f"invoke-{case}"
    if unsupported(key, engine, case):
        if any((folder / "forks").glob(f"*/{engine}-{name}.*")):
            raise ValueError(f"Unexpected measurement for unsupported {engine} {case}")
        return None
    data = aggregate(folder, engine, SUITE, name, profile)
    mx = []
    for i in range(data["forks"]):
        raw = (folder / "forks" / str(i) / f"{engine}-{name}.mx").read_text()
        mx.append(allocation(raw, key, engine, case, profile))
    return (list(map(mean, data["primaryMetric"]["rawData"])),
            list(map(mean, data["secondaryMetrics"]["gc.alloc.rate.norm"]["rawData"])), mx)


def validate_plan(plan, cases, profile):
    expected = [[list(trial) for trial in batch] for batch in trials(cases, profile)]
    if not expected or plan != expected:
        raise ValueError("Missing or altered paired Java schedule")


def verify_archive(folder, key, engine, cases):
    verify_route_code((folder / f"{engine}.borrowed.txt").read_text(), engine)
    supported = []
    for case in cases:
        if unsupported(key, engine, case):
            verify_failure_trace((folder / f"{engine}.{case}.txt").read_text(), engine)
        else:
            supported.append(case)
    validate_setup((folder / f"{engine}.setup.txt").read_text(), key, engine, supported)


def read_shard(folder, shard, before, after, profile):
    from compare_budgets import checked_dependencies, measured
    data = measured(folder / "inputs.json")
    cases = SHARDS[shard]
    info, work = data["inputs"], data["workload"]
    if (before != ORIGINAL or not re.fullmatch("[a-f0-9]{40}", after) or before == after
            or info["before"]["revision"] != before or info["after"]["revision"] != after
            or any(info[key]["dirty"] is not False for key in SIDES)
            or data["profile"] != profile or data["cases"] != list(cases)
            or data["settings"] != list(paired_settings(profile, None, SUITE)[:4])
            or data["jvmArgs"] != JAVA[1:] or data["mx"] != list(BATCHES[profile])
            or not data["java"] or not data["platform"]):
        raise ValueError(f"Unexpected {shard} inputs or profile")
    validate_plan(data["plan"], cases, profile)
    for group in ("variants", "bytecode"):
        if (set(work[group]) != set(ENGINES)
                or any(not re.fullmatch("[a-f0-9]{64}", digest) for digest in work[group].values())):
            raise ValueError(f"Missing {group} identity for {shard}")
    panel = {}
    external = {}
    for engine in ENGINES:
        external[engine] = require_same({
            key: checked_dependencies(work, engine, data["artifacts"][key][engine], info[key]) for key in SIDES})
    vms = set()
    for key in SIDES:
        root = folder / key / SUITE
        expected = set()
        for engine in ENGINES:
            verify_archive(root, key, engine, cases)
            for case in cases:
                sample = samples(root, key, engine, case, profile)
                panel.setdefault((engine, case), []).append(sample)
                if sample is None:
                    continue
                for i in range(len(data["plan"])):
                    path = root / "forks" / str(i) / f"{engine}-invoke-{case}.json"
                    entry, = measured(path)
                    vms.add(tuple(entry[name] for name in ("jdkVersion", "vmName", "vmVersion")))
                    expected.update((path, path.with_suffix(".mx")))
        if expected != {p for p in (root / "forks").rglob("*") if p.is_file()}:
            raise ValueError(f"Unexpected trial files in {shard} {key}")
    if len(vms) != 1:
        raise ValueError(f"Different benchmark JVMs in {shard}")
    return (work, data["java"], data["platform"], vms.pop(), external, info), panel


def summarize(output, folders, info, cases, profile):
    from compare_budgets import margin
    lines = ["# Paired Java calls on preallocated arrays", "",
             f"{profile} • {ORIGINAL} → {info['after']['revision']}", "",
             "The caller resolves each handle once and passes the same Object[] including the receiver. "
             "Reflekt runs without Full or the fallback module. Full and Lite are controls. "
             "Arity excludes the receiver. More adds two Int slots before the special parameter. "
             "nullable and nullBound pass an Int and null to the same T : Int? method. "
             "exactLong and widen pass Long and Short to the same Long parameter. "
             "The original index rejects Short. Its verified failures have no numerical baseline.", "",
             "Each cell shows before → after and a paired 95% delta interval across JVM means for standard runs. "
             "GC includes background threads. MX counts the calling thread only in separate JVMs with a volatile sink. "
             "Compare within each harness. Smoke and quick runs are diagnostic only.", "",
             "| Case | Engine | ns/op | GC B/op | MX B/op |", "| --- | --- | ---: | ---: | ---: |"]
    for case in cases:
        for engine in ENGINES:
            before, after = [samples(folders[key], key, engine, case, profile) for key in SIDES]
            row = [case, engine]
            for i, values in enumerate(after):
                base = f"{mean(before[i]):.6g}" if before else "unsupported"
                interval = ""
                if before and profile == "standard":
                    low, high = margin(before[i], values, 1, paired=True)
                    interval = f" [{low:+.4g}, {high:+.4g}]"
                row.append(f"{base} → {mean(values):.6g}{interval}")
            lines.append("| " + " | ".join(row) + " |")
    (output / "summary.md").write_text("\n".join(lines) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    parser.add_argument("--shard", choices=SHARDS)
    parser.add_argument("--check", action="store_true", help="Verify both revisions without running JMH or MX counters")
    args = parser.parse_args()
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    info = {key: inputs(root) for key, root in roots.items()}
    if any(item["dirty"] for item in info.values()):
        raise ValueError("A paired runtime audit requires clean checkouts")
    output = args.output.resolve()
    cases = SHARDS.get(args.shard, CASES)
    folders = {key: output / key / SUITE for key in SIDES}
    for folder in folders.values():
        folder.mkdir(parents=True, exist_ok=False)
    with ExitStack() as stack:
        projects = {key: stack.enter_context(consumer("borrowed-", root)) for key, root in roots.items()}
        work, paths, artifacts = prepare(projects, info, folders, cases)
        verify_files(roots, info, paths, artifacts)
        plan = [] if args.check else list(trials(cases, args.profile))
        write(output / "inputs.json", dict(inputs=info, workload=work, artifacts=artifacts, cases=cases, plan=plan,
              java=subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
              platform=f"{platform.system()} {platform.machine()}", profile=args.profile, jvmArgs=JAVA[1:],
              settings=paired_settings(args.profile, None, SUITE)[:4], mx=BATCHES[args.profile]))
        if args.check:
            return
        measure(paths, folders, plan, args.profile)
        verify_files(roots, info, paths, artifacts)
    summarize(output, folders, info, cases, args.profile)


if __name__ == "__main__":
    main()
