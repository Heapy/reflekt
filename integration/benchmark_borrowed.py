"""Pair KCallable.call with borrowed Java arrays or fresh Kotlin vararg arrays."""
import argparse
from contextlib import ExitStack
from pathlib import Path
import platform
import re
import shutil
from statistics import mean
import subprocess

import arity_checks as arity
import body_checks as bodies
from allocation_samples import BATCHES, parse_batches
from benchmark import JAVA, PROFILES, prepare_api, run_jmh
from benchmark_forks import validate_entry
from benchmark_inputs import CLASSPATH_PROTOCOL, ROOT, consumer, fingerprint, inputs, resolved_jars, verify_inputs
from benchmark_runtime_pair import (CALL_SHARDS, CLASSES, ORIGINAL, SIDES, aggregate, engines, matrix_bytecode,
                                    paired_settings, schedule, write)
from benchmark_workload import dependencies, require_same, workload
from borrowed_checks import handle, unsupported, validate_setup, verify_failure_trace, verify_route, verify_route_code, verify_setup

SUITE = "borrowed"
ENGINES = engines(SUITE)
SHARDS = CALL_SHARDS[SUITE]
CASES = tuple(case for names in SHARDS.values() for case in names)
SOURCE = Path("api-benchmarks/src")
CHECKS = {"arity": arity, "bodies": bodies}


def install(projects, info, *, suite=SUITE):
    if (info["before"]["revision"] != ORIGINAL or "runtime" not in info["before"]["published"]
            or "reflekt-core" not in info["after"]["published"]):
        raise ValueError(f"Expected original {ORIGINAL} and a post-split candidate")
    work = require_same({key: workload(project, "api") for key, project in projects.items()})
    source = projects["after"] / SOURCE
    probe = source / "main/java/perf/AllocationProbe.java"
    work.update(probe=fingerprint(probe), variants={}, bytecode={})
    for key, project in projects.items():
        dest = project / SOURCE / "main"
        if any(dest.rglob("Borrowed*")) or suite == "bodies" and any(dest.rglob("Body*")):
            raise ValueError(f"{suite} workload already present")
        if key == "before":
            shutil.copyfile(probe, dest / "java/perf/AllocationProbe.java")
        if suite == "arity":
            arity.install(project, source)
        elif suite == "bodies":
            path = "kotlin/perf/BodyRoute.kt"
            shutil.copyfile(source / "bodies" / path, dest / path)
        else:
            shutil.copyfile(source / "borrowed/kotlin/perf/BorrowedTarget.kt", dest / "kotlin/perf/BorrowedTarget.kt")
    return work


def install_route(projects, engine, *, suite=SUITE):
    wide = suite == "bodies"
    name = "BodyCalls" if wide else "Borrowed"
    path = f"java/perf/{name}.java"
    driver = (projects["after"] / SOURCE / suite / path).read_text()
    api = "kotlinx.reflect.lite" if engine in ("lite", "reflektLite") else "kotlin.reflect"
    driver = driver.replace("import kotlin.reflect.KCallable;", f"import {api}.KCallable;")
    route = "method" if wide else "mirror(type).members.single { it.name == name }"
    if engine == "reflekt":
        # Kotlin normally resolves a callable at .call. The measured caller is Java, so resolve once at setup.
        route = f"io.heapy.reflekt.resolution.indexedCallable({route})"
    function = f"resolved(method: {api}.KCallable<*>)" if wide else "borrowed(type: Class<BorrowedTarget>, name: String)"
    lookup = f"package perf\n\ninternal fun {function} =\n    {route}\n"
    helper = "kotlin/perf/BodyLookup.kt" if wide else "kotlin/perf/BorrowedLookup.kt"
    for project in projects.values():
        dest = project / SOURCE / "main"
        (dest / path).write_text(driver)
        (dest / helper).write_text(lookup)
    shared = require_same({key: workload(project, "api") for key, project in projects.items()})
    if engine == "reflekt":
        # The pre-split artifact published this helper one package higher.
        before = projects["before"] / SOURCE / "main" / helper
        before.write_text(lookup.replace(".resolution.indexedCallable(", ".indexedCallable("))
    return shared["sha256"]


def prepare(projects, info, folders, cases, *, suite=SUITE):
    work = install(projects, info, suite=suite)
    if suite == "arity":
        common = require_same({key: workload(project, "api") for key, project in projects.items()})
    paths = {key: {} for key in SIDES}
    artifacts = {key: {} for key in SIDES}
    for engine in ENGINES:
        work["variants"][engine] = common["sha256"] if suite == "arity" else install_route(projects, engine, suite=suite)
        for key in SIDES:
            paths[key][engine], artifacts[key][engine] = prepare_api(
                projects[key], engine, output=folders[key], published=info[key]["published"], allow_legacy=key == "before")
            if suite in CHECKS:
                CHECKS[suite].check(paths[key][engine], key, engine, cases, folders[key])
                if suite == "bodies":
                    artifacts[key][engine]["receipts"] = bodies.receipts(folders[key], engine)
            else:
                verify_route(paths[key][engine], engine, folders[key])
                verify_setup(paths[key][engine], key, engine, cases, folders[key])
        require_same({key: dependencies(work, artifacts[key][engine], info[key]) for key in SIDES})
        work["bytecode"][engine] = require_same({
            key: matrix_bytecode(paths[key][engine], suite, engine, legacy=key == "before") for key in SIDES})
    return work, paths, artifacts


def verify_files(roots, info, paths, artifacts):
    for key, root in roots.items():
        verify_inputs(info[key], root)
        for engine in ENGINES:
            if resolved_jars(paths[key][engine]) != artifacts[key][engine]["classpath"]:
                raise ValueError(f"Runtime classpath changed for {key} {engine}")


def trials(cases, profile, *, suite=SUITE):
    selection = tuple(f"invoke-{case}" for case in cases)
    for batch in schedule(suite, profile, selection=selection)["warm"]:
        round_ = []
        for engine, name, first in batch:
            case = name.removeprefix("invoke-")
            order = SIDES if first == "before" else reversed(SIDES)
            round_.append((engine, case, [key for key in order if not unsupported(key, engine, case)]))
        yield round_


def allocation(text, key, engine, case, profile, *, owners=None):
    operation, owner, raw = text.split(maxsplit=2)
    count, _, batches = BATCHES[profile]
    sample = parse_batches(raw, batches)
    expected = handle(key, engine) if owners is None else owners[case]
    if operation != case or owner != expected or sample["operations"] != count:
        raise ValueError(f"Unexpected allocation trial for {key} {engine} {case}")
    return mean(sample["bytes"]) / count


def measure(paths, folders, plan, profile, *, suite=SUITE, owners=None):
    settings = (1, *paired_settings(profile, None, suite)[1:])
    benchmark = CLASSES[suite] + ".invoke"
    probe = arity.PROBE if suite == "arity" else CLASSES[suite]
    for i, batch in enumerate(plan):
        for engine, case, keys in batch:
            for key in keys:
                target = folders[key] / "forks" / str(i) / f"{engine}-invoke-{case}.json"
                target.parent.mkdir(parents=True, exist_ok=True)
                result, = run_jmh(paths[key][engine], benchmark, target, settings, count=case)
                validate_entry(result, benchmark, settings, count=case)
            # Keep each before/after pair contiguous in both harnesses. Reverse allocation order.
            for key in reversed(keys):
                target = folders[key] / "forks" / str(i) / f"{engine}-invoke-{case}.mx"
                raw = subprocess.check_output([*JAVA, "-cp", paths[key][engine], probe, case,
                                               *map(str, BATCHES[profile])], timeout=180, text=True)
                target.write_text(raw)
                allocation(raw, key, engine, case, profile, owners=owners[key, engine] if suite in CHECKS else None)


def samples(folder, key, engine, case, profile, *, suite=SUITE, owners=None):
    name = f"invoke-{case}"
    if unsupported(key, engine, case):
        if any((folder / "forks").glob(f"*/{engine}-{name}.*")):
            raise ValueError(f"Unexpected measurement for unsupported {engine} {case}")
        return None
    data = aggregate(folder, engine, suite, name, profile)
    mx = []
    for i in range(data["forks"]):
        raw = (folder / "forks" / str(i) / f"{engine}-{name}.mx").read_text()
        mx.append(allocation(raw, key, engine, case, profile, owners=owners))
    return (list(map(mean, data["primaryMetric"]["rawData"])),
            list(map(mean, data["secondaryMetrics"]["gc.alloc.rate.norm"]["rawData"])), mx)


def validate_plan(plan, cases, profile, *, suite=SUITE):
    expected = [[list(trial) for trial in batch] for batch in trials(cases, profile, suite=suite)]
    if not expected or plan != expected:
        raise ValueError(f"Missing or altered paired {suite} schedule")


def verify_archive(folder, key, engine, cases):
    verify_route_code((folder / f"{engine}.borrowed.txt").read_text(), engine)
    supported = []
    for case in cases:
        if unsupported(key, engine, case):
            verify_failure_trace((folder / f"{engine}.{case}.txt").read_text(), engine)
        else:
            supported.append(case)
    validate_setup((folder / f"{engine}.setup.txt").read_text(), key, engine, supported)


def read_shard(folder, shard, before, after, profile, *, suite=SUITE):
    from compare_budgets import checked_dependencies, measured
    data = measured(folder / "inputs.json")
    cases = CALL_SHARDS[suite][shard]
    info, work = data["inputs"], data["workload"]
    if (before != ORIGINAL or not re.fullmatch("[a-f0-9]{40}", after) or before == after
            or info["before"]["revision"] != before or info["after"]["revision"] != after
            or any(info[key]["dirty"] is not False for key in SIDES)
            or data.get("suite", SUITE) != suite or data["profile"] != profile or data["cases"] != list(cases)
            or data["settings"] != list(paired_settings(profile, None, suite)[:4])
            or data["jvmArgs"] != JAVA[1:] or data["mx"] != list(BATCHES[profile])
            or not data["java"] or not data["platform"]):
        raise ValueError(f"Unexpected {shard} inputs or profile")
    if suite in CHECKS and any(info[key].get("classpathProtocol") != CLASSPATH_PROTOCOL for key in SIDES):
        raise ValueError(f"Missing Kotlin {suite} classpath protocol")
    validate_plan(data["plan"], cases, profile, suite=suite)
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
    check = CHECKS[suite].verify_archive if suite in CHECKS else verify_archive
    for key in SIDES:
        root = folder / key / suite
        expected = set()
        for engine in ENGINES:
            owners = check(root, key, engine, cases)
            if suite == "bodies" and bodies.receipts(root, engine) != data["artifacts"][key][engine].get("receipts"):
                raise ValueError(f"Changed {key} {engine} body evidence")
            for case in cases:
                sample = samples(root, key, engine, case, profile, suite=suite, owners=owners)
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


def summarize(output, folders, info, cases, profile, *, suite=SUITE, owners=None):
    from compare_budgets import margin
    if suite == "bodies":
        title = "wide constructors, explicit defaults and checked methods"
        detail = ("Java passes a borrowed Object[]. Kotlin creates its varargs and boxes integers at the call site. "
                  "Default3 and Checked3 receive all arguments explicitly. Only Checked3 uses a checked body.")
    elif suite == "arity":
        title = "Kotlin calls with fresh vararg arrays"
        detail = ("ArgumentCount passes one receiver and 0–10 boxed Int values of 1234. "
                  "The vararg array is created at the Kotlin call site. Allocation totals also include boxing.")
    else:
        title = "Java calls on preallocated arrays"
        detail = ("The caller resolves each handle once and passes the same Object[] including the receiver. "
                  "More adds two Int slots before the special parameter. "
                  "nullable and nullBound pass an Int and null to the same T : Int? method. "
                  "exactLong and widen pass Long and Short to the same Long parameter. "
                  "The original index rejects Short. Its verified failures have no numerical baseline.")
    lines = [f"# Paired {title}", "", f"{profile} • {ORIGINAL} → {info['after']['revision']}", "",
             detail + " Arity excludes the receiver. Reflekt runs without Full or fallback. Full and Lite are controls.", "",
             "Each cell shows before → after and a paired 95% delta interval across JVM means for standard runs. "
             "GC includes background threads. MX counts the calling thread only in separate JVMs with a volatile sink. "
             "Compare within each harness. Smoke and quick runs are diagnostic only.", "",
             "| Case | Engine | ns/op | GC B/op | MX B/op |", "| --- | --- | ---: | ---: | ---: |"]
    for case in cases:
        for engine in ENGINES:
            before, after = [samples(folders[key], key, engine, case, profile, suite=suite,
                                     owners=owners[key, engine] if suite in CHECKS else None) for key in SIDES]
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
    parser.add_argument("--suite", choices=CALL_SHARDS, default=SUITE)
    parser.add_argument("--shard")
    parser.add_argument("--check", action="store_true", help="Verify both revisions without running JMH or MX counters")
    args = parser.parse_args()
    suite = args.suite
    shards = CALL_SHARDS[suite]
    if args.shard is not None and args.shard not in shards:
        parser.error(f"{suite} shards are {', '.join(shards)}")
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    info = {key: inputs(root) for key, root in roots.items()}
    if any(item["dirty"] for item in info.values()):
        raise ValueError("A paired runtime audit requires clean checkouts")
    output = args.output.resolve()
    cases = shards[args.shard] if args.shard else tuple(case for group in shards.values() for case in group)
    folders = {key: output / key / suite for key in SIDES}
    for folder in folders.values():
        folder.mkdir(parents=True, exist_ok=False)
    with ExitStack() as stack:
        projects = {key: stack.enter_context(consumer(f"{suite}-", root)) for key, root in roots.items()}
        work, paths, artifacts = prepare(projects, info, folders, cases, suite=suite)
        verify_files(roots, info, paths, artifacts)
        plan = [] if args.check else list(trials(cases, args.profile, suite=suite))
        write(output / "inputs.json", dict(suite=suite, inputs=info, workload=work, artifacts=artifacts, cases=cases, plan=plan,
              java=subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
              platform=f"{platform.system()} {platform.machine()}", profile=args.profile, jvmArgs=JAVA[1:],
              settings=paired_settings(args.profile, None, suite)[:4], mx=BATCHES[args.profile]))
        if args.check:
            return
        owners = {(key, engine): CHECKS[suite].verify_archive(folders[key], key, engine, cases)
                  for key in SIDES for engine in ENGINES} if suite in CHECKS else None
        measure(paths, folders, plan, args.profile, suite=suite, owners=owners)
        verify_files(roots, info, paths, artifacts)
    summarize(output, folders, info, cases, args.profile, suite=suite, owners=owners)


if __name__ == "__main__":
    main()
