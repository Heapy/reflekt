"""Interleave fresh JVMs for first access and retained metadata at different catalog densities."""
import argparse
from contextlib import ExitStack
import gzip
import json
import os
from pathlib import Path
import random
import re
import shutil
from statistics import median
import subprocess
from tempfile import TemporaryDirectory
import time

from benchmark import API, JAVA
from benchmark_forks import elapsed
from benchmark_inputs import ROOT, check_input, consumer, inputs, raw_json, resolved_jars, same, verify_inputs
from benchmark_scale import build, check_application, check_size, footprint, write_model
from benchmark_workload import dependencies, require_same, workload
from compare_budgets import checked_dependencies, median_margin
from replay import digest, gradle_distribution, toolchain
from scale_compilation import SAMPLE, source_inventory

# Latency rounds, memory rounds and (catalog size, methods per class) pairs.
PROFILES = {
    "smoke": (1, 1, [(3, 2)]),
    "quick": (3, 2, [(32, 1), (32, 16)]),
    "standard": (12, 6, [(32, 1), (32, 64), (256, 8), (1024, 1)]),
}
PROBE = ROOT / "integration/profile"


def histogram(output):
    rows = re.findall(r"^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)", output, re.MULTILINE)
    totals = re.findall(r"^Total\s+(\d+)\s+(\d+)\s*$", output, re.MULTILINE)
    if not rows or len(totals) != 1:
        raise ValueError("Missing or repeated GC class histogram")
    instances, heap = map(int, totals[0])
    sizes = dict(reflekt=0, full=0, lite=0)
    entries = count = size = 0
    for number, amount, name in rows:
        number, amount = int(number), int(amount)
        count += number
        size += amount
        if name in ("io.heapy.reflekt.index.TypeEntry", "io.heapy.reflekt.TypeEntry"):
            entries += number
        for prefix, engine in (("io.heapy.reflekt.", "reflekt"), ("kotlin.reflect.jvm.internal.", "full"),
                               ("kotlinx.reflect.lite.", "lite")):
            if name.startswith(prefix):
                sizes[engine] += amount
    if (count, size) != (instances, heap):
        raise ValueError("Incomplete histogram or unrecognized VM output")
    return dict(instances=instances, heap=heap, entries=entries, **sizes)


def snapshot(section, heap_only):
    if heap_only:
        return histogram(section)
    line, _, body = section.partition("\n")
    pools = re.fullmatch(r"POOLS metaspace=([1-9]\d*) classSpace=([1-9]\d*)", line)
    if not pools or int(pools[2]) > int(pools[1]):
        raise ValueError(f"Invalid HotSpot pool snapshot: {line}")
    return dict(histogram(body), metaspace=int(pools[1]), classSpace=int(pools[2]))


def observed(output, touched, expected, memory, *, heap_only=False):
    lines = re.findall(r"^(OPENED|LOAD|FIRST|REPEAT) (.+)$", output, re.MULTILINE)
    if [name for name, _ in lines] != ["OPENED", "LOAD", "FIRST", "REPEAT"]:
        raise ValueError("Incomplete or repeated probe")
    opened, load, first, repeat = (json.loads(value) for _, value in lines)
    if type(opened) is not int or opened != expected:
        raise ValueError(f"Touched {touched} classes, expected {expected} opened files but saw {opened}")
    if any(not isinstance(values, list) or len(values) != touched for values in (first, repeat)) or any(
            type(n) is not int or n <= 0 for n in [load, *first, *repeat]):
        raise ValueError("Missing or invalid class timings")
    markers = re.findall(r"^(BEFORE|AFTER|POOLS|OPENED)\b", output, re.M)
    expected_markers = ["BEFORE", "AFTER"] if heap_only else ["BEFORE", "POOLS", "AFTER", "POOLS"]
    if markers != (expected_markers if memory else []) + ["OPENED"]:
        raise ValueError("Missing or unexpected probe instrumentation")
    if not memory:
        return dict(opened=opened, load=load, first=first, repeat=repeat)
    _, body = output.split("BEFORE\n")
    before, after = (snapshot(section, heap_only) for section in body.split("AFTER\n"))
    if before["entries"] or after["entries"] != expected:
        raise ValueError(f"Opened {opened} provider files but live type entries changed "
                         f"from {before['entries']} to {after['entries']}")
    return dict(opened=opened, before=before, after=after, liveBytes=after["heap"] - before["heap"])


def gc_pauses(log, memory):
    pauses = re.findall(r"Pause (.*?) ([0-9.]+)ms$", log, re.MULTILINE)
    if (not pauses and not re.search(r"\[gc\s*\] Using \S+", log)) or len(pauses) != log.count("Pause "):
        raise ValueError("Missing or incomplete GC log")
    inspections = sum(label.startswith("Full (Heap Inspection Initiated GC)") for label, _ in pauses)
    if inspections != (3 if memory else 0):
        raise ValueError(f"Unexpected number of full collections for heap inspection: {inspections}")
    return [float(ms) for _, ms in pauses]


def verify_classpath(cp, row):
    if resolved_jars(cp, "scale.jar") != [row["setupBuild"]["application"], *row["runtimeJars"]]:
        raise ValueError("Measured application or dependency changed after compilation")


def schedule(trial):
    engines = API.copy()
    random.Random(731 + trial).shuffle(engines)
    pair = ("after", "before") if trial % 2 else ("before", "after")
    return [(engine, revision) for engine in engines for revision in pair]


def widths(width):
    if width < 1:
        raise ValueError("A model must expose plus()")
    return "".join(f"    fun extra{i}() = number + {i}\n" for i in range(1, width))


def model(path, name, width, *, edited=False):
    write_model(path, name, edited)
    file = path / (name + ".kt")
    prefix, end = file.read_text().rsplit("}", 1)
    file.write_text(prefix + widths(width) + "}" + end)


def sources(project, count, width):
    path = project / "scale/src/main/kotlin"
    shutil.copyfile(PROBE / "Survey.kt", path / "Survey.kt")
    for n in range(count):
        model(path, f"Extra{n}" if n else "Sample", width)
    return {**workload(project, "scale"), "allSources": digest(project / "scale/src")}


def compile_pair(project, engine, width, published, observer, row):
    case, row["setupBuild"] = build(project, engine, True, None, row, published, record_sources=True)
    # Survey.kt asserts the original arithmetic. Keep the exact clean binary across the IC check.
    jar, *dependencies = case[0].split(os.pathsep)
    snapshot = shutil.copyfile(jar, observer / "scale.jar")
    cp = os.pathsep.join([str(snapshot), *dependencies])
    sample = project / SAMPLE
    original = sample.read_bytes()
    try:
        model(sample.parent, sample.stem, width, edited=True)
        _, row["editBuild"] = build(project, engine, False, None, row, published, record_sources=True)
    finally:
        sample.write_bytes(original)
    if row["setupBuild"]["application"] == row["editBuild"]["application"]:
        raise ValueError(f"{engine} application unchanged after editing {sample.name}")
    verify_classpath(cp, row)
    return cp


def prepare(projects, revisions, count, width):
    work = require_same({key: sources(project, count, width) for key, project in projects.items()})
    rows, commands = {}, {}
    for engine, key in schedule(0):
        print(f"Preparing {count} classes × {width} methods, {key} {engine}")
        project, info = projects[key], revisions[key]
        row = rows.setdefault(engine, {}).setdefault(key, {})
        observer = project / "observer" / engine
        observer.mkdir(parents=True)
        cp = compile_pair(project, engine, width, info["published"], observer, row)
        old = "runtime" in info["published"]
        row["size"] = footprint(cp, engine, count, allow_legacy=old)
        subprocess.run(["javac", "-proc:none", "-cp", cp, "-d", observer,
                        PROBE / "HeapProbe.java", PROBE / "ProviderFiles.java"], check=True)
        index = ("io.heapy.reflekt." + ("" if old else "index.") + "IndexKt") if engine.startswith("reflekt") else "none"
        commands[engine, key] = (cp, observer, index)
    for engine, values in rows.items():
        require_same({key: dependencies(work, row, revisions[key]) for key, row in values.items()})
    return work, rows, commands


def launch(command, total, width, touched, memory, target):
    cp, observer, index = command
    kind = "memory" if memory else "latency"
    gc_log = target.with_suffix(".gc")
    args = [*JAVA, f"-Xlog:gc=info:file={gc_log}", "-cp", cp + os.pathsep + str(observer), "perf.HeapProbe",
            str(touched), str(width), kind, index, str(total)]
    start = time.perf_counter_ns()
    run = subprocess.run(args, stdout=subprocess.PIPE, text=True, timeout=180, check=True)
    wall = time.perf_counter_ns() - start
    with gzip.open(target.with_suffix(".txt.gz"), "wt") as stream:
        stream.write(run.stdout)
    sample = observed(run.stdout, touched, touched if index != "none" else 0, memory)
    sample.update(processNs=wall, pausesMs=gc_pauses(gc_log.read_text(), memory))
    return sample


def compare(a, b):
    return median_margin(a, b, 1, paired=True), median(a), median(b)


def report(data, *, heap_only=False, observations=None):
    lines = ["# First access and retained metadata", "",
             f"{data['profile']} · {data['revisions']['before']['revision']} → {data['revisions']['after']['revision']}", "",
             "Only standard runs on clean checkouts support comparisons. Filesystem caches are uncontrolled.",
             "Class loading and JVM launch are outside the measured lookup. The first call constructs an object, "
             "finds a member and invokes it. Each round uses fresh JVMs for each revision and engine.",
             "Live heap is the change between two full-GC histograms in a separate process. Engine bytes count only "
             "live objects in the selected runtime packages. They are shallow sizes, excluding shared collections and arrays.",
             "Intervals resample paired rounds at 95%. A range crossing zero is inconclusive.", ""]
    if not heap_only:
        lines += ["Metaspace and Compressed Class Space are JVM-wide used-byte changes after heap inspections. "
                  "HotSpot includes class space in Metaspace. These are overlapping measurements.", ""]
    if any(info["dirty"] for info in data["revisions"].values()):
        lines += ["Local changes detected. Do not publish these results.", ""]
    for shape in data["cases"]:
        lines += [f"## {shape['classes']} classes × {shape['width']} methods", "",
                  "One clean build and one Sample.kt body edit per revision. These setup timings are descriptive. "
                  "Use repeated paired builds for regression decisions.", "",
                  "| Engine | Revision | Clean files | Edit files | Clean Kotlin ms | Edit Kotlin ms | Providers |",
                  "| --- | --- | ---: | ---: | ---: | ---: | ---: |"]
        for engine, sides in shape["artifacts"].items():
            for side, row in sides.items():
                clean, edit = row["setupBuild"], row["editBuild"]
                lines.append(f"| {engine} | {side} | {len(clean['compilation']['files'])} | "
                             f"{len(edit['compilation']['files'])} | {clean['kotlinMs']:.0f} | {edit['kotlinMs']:.0f} | "
                             f"{row['size']['providers']} |")
        lines += ["", "| Engine | Touched | Opened files | Metric | Before | After | Δ 95% |",
                  "| --- | ---: | ---: | --- | ---: | ---: | --- |"]
        for touched, samples in shape["trials"].items():
            for engine, sides in samples.items():
                opened, = {sample["opened"] for side in sides.values() for trials in side.values() for sample in trials}
                fields = [("First class", "ms", "latency", lambda x: x["first"][0] / 1e6),
                          ("Repeat", "µs", "latency", lambda x: median(x["repeat"]) / 1e3),
                          ("Live heap", "KiB", "memory", lambda x: x["liveBytes"] / 1024),
                          ("Engine", "KiB", "memory", lambda x: sum(x["after"][k] - x["before"][k]
                                                                   for k in ("reflekt", "full", "lite")) / 1024)]
                if not heap_only:
                    for key, label in (("metaspace", "Metaspace"), ("classSpace", "Compressed Class Space")):
                        fields.append((label, "KiB", "memory",
                                       lambda x, k=key: (x["after"][k] - x["before"][k]) / 1024))
                if int(touched) > 1:
                    fields.insert(1, ("Next classes", "µs", "latency", lambda x: median(x["first"][1:]) / 1e3))
                for label, unit, kind, value in fields:
                    ci, left, right = compare(*([value(x) for x in sides[rev][kind]] for rev in ("before", "after")))
                    if observations is not None:
                        observations.append(dict(classes=shape["classes"], width=shape["width"], engine=engine,
                                                 touched=int(touched), opened=opened, metric=label, unit=unit,
                                                 before=left, after=right, change95=ci))
                    delta = "–" if ci is None else f"{ci[0]:+.2f} … {ci[1]:+.2f}"
                    lines.append(f"| {engine} | {touched} | {opened} | {label} {unit} | {left:.2f} | {right:.2f} | {delta} |")
        lines.append("")
    return "\n".join(lines)


def replay_fork(target, engine, touched, memory, stored, heap_only):
    with gzip.open(target.with_suffix(".txt.gz"), "rt") as stream:
        opened = touched if engine.startswith("reflekt") else 0
        actual = observed(stream.read(), touched, opened, memory, heap_only=heap_only)
    actual["pausesMs"] = gc_pauses(target.with_suffix(".gc").read_text(), memory)
    # The observer's parent timed the process. Its duration is absent from both raw files.
    elapsed = stored.get("processNs")
    if type(elapsed) is not int or elapsed <= 0:
        raise ValueError(f"Invalid process duration for {target.name}")
    actual["processNs"] = elapsed
    if json.dumps(actual, sort_keys=True) != json.dumps(stored, sort_keys=True):
        raise ValueError(f"Raw JVM evidence differs for {target.name}")


def check_setup(shape, revisions, classpaths):
    # Recreate only the source inputs. No archived class or Gradle script is executed.
    with TemporaryDirectory() as work:
        project = Path(work)
        shutil.copytree(ROOT / "integration/scale/src", project / "scale/src")
        shutil.copyfile(ROOT / "integration/settings.gradle.kts", project / "settings.gradle.kts")
        workload_inputs = sources(project, shape["classes"], shape["width"])
        same(shape["workload"], workload_inputs, "metadata workload")
        inventories = {e: sorted(source_inventory(project, e)) for e in API}
    if set(shape["artifacts"]) != set(API):
        raise ValueError("Missing or unexpected metadata engines")
    for engine, sides in shape["artifacts"].items():
        if set(sides) != set(revisions):
            raise ValueError(f"Incomplete {engine} metadata setup")
        paths, binaries = {}, {}
        for side, row in sides.items():
            size = row["size"]
            check_size(size, engine, shape["classes"])
            paths[side] = checked_dependencies(workload_inputs, engine, row, revisions[side])
            same(row["runtimeJars"], classpaths.setdefault((side, engine), row["runtimeJars"]), "runtime JARs")
            apps = binaries[side] = {}
            for key, phase, files in (("setupBuild", "clean", inventories[engine]), ("editBuild", "incremental", [SAMPLE])):
                build_info = row[key]
                elapsed(build_info, "kotlinMs")
                same(build_info["compilation"]["files"], files, f"{engine} {phase} inputs")
                check_application(build_info, engine, phase, size, apps)
        require_same(paths)
        if not engine.startswith("reflekt"):
            require_same(binaries)


def check_setup_inputs(data, after):
    revisions = data["revisions"]
    if set(revisions) != {"before", "after"}:
        raise ValueError("Expected two revisions for the metadata probe")
    for side, info in revisions.items():
        check_input(info, side, after)
    same(data["java"], JAVA, "JVM settings")
    same(data["observer"], digest(PROBE), "metadata observer")
    same(data["filesystemCache"], "uncontrolled", "filesystem cache")
    host = data["host"]
    same(host["gradle"], gradle_distribution(), "Gradle")
    if (not re.match(r'(?:openjdk|java) version "17\.', host["java"]) or host["system"] not in ("Linux", "Darwin")
            or not host["machine"] or not host["python"]):
        raise ValueError("Expected a complete JDK 17 metadata host")
    classpaths = {}
    for case in data["cases"]:
        check_setup(case, revisions, classpaths)


def replay(folder, *, heap_only=False, after=None, observations=None):
    data = raw_json(folder / "measurements.json")
    latency, memory, shapes = PROFILES[data["profile"]]
    if [(x["classes"], x["width"]) for x in data["cases"]] != shapes:
        raise ValueError("Incomplete metadata profile")
    if after is not None or (data["profile"] == "standard" and not heap_only):
        check_setup_inputs(data, after if after is not None else data["revisions"]["after"]["revision"])
    expected = set()
    for case in data["cases"]:
        total = case["classes"]
        directory = folder / f"{total}x{case['width']}"
        if set(case["trials"]) != {str(n) for n in (1, min(32, total), total)}:
            raise ValueError(f"Unexpected class counts in {directory.name}")
        for touched, samples in case["trials"].items():
            if set(samples) != set(API):
                raise ValueError("Unexpected engine set")
            for engine, sides in samples.items():
                if set(sides) != {"before", "after"}:
                    raise ValueError(f"Missing comparison for {engine}")
                for side, modes in sides.items():
                    if {mode: len(rows) for mode, rows in modes.items()} != {"memory": memory, "latency": latency}:
                        raise ValueError(f"Unexpected fork counts for {engine} {side}")
                    for mode, rows in modes.items():
                        for i, sample in enumerate(rows):
                            path = directory / f"{engine}-{touched}-{side}-{mode}-{i}"
                            replay_fork(path, engine, int(touched), mode == "memory", sample, heap_only)
                            expected.update((path.with_suffix(".txt.gz"), path.with_suffix(".gc")))
    if expected != set(folder.glob("*/*.txt.gz")) | set(folder.glob("*/*.gc")):
        raise ValueError("Unexpected raw JVM files")
    verified = []
    if report(data, heap_only=heap_only, observations=verified) != (folder / "summary.md").read_text():
        raise ValueError("Stored metadata summary differs from replay")
    if observations is not None:
        observations.extend(verified)
    return len(expected) // 2


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--baseline", type=Path)
    source.add_argument("--replay", type=Path)
    parser.add_argument("--after", help="Pin the expected candidate and verify setup inputs on replay")
    parser.add_argument("--heap-only", action="store_true", help="Replay archives predating pool observations")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--profile", choices=PROFILES)
    args = parser.parse_args()
    if args.replay:
        if args.output or args.profile:
            parser.error("Replay reads the recorded profile in place")
        print(f"Verified {replay(args.replay, heap_only=args.heap_only, after=args.after)} JVM observations")
        return
    if not args.output or args.heap_only or args.after:
        parser.error("Collection requires --output and both memory pools")
    args.profile = args.profile or "standard"
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    revisions = {k: inputs(root) for k, root in roots.items()}
    if args.profile == "standard" and any(info["dirty"] for info in revisions.values()):
        parser.error("Use clean checkouts for the standard profile")
    data = dict(profile=args.profile, revisions=revisions, host=toolchain(), java=JAVA, observer=digest(PROBE),
                filesystemCache="uncontrolled", cases=[])
    latency, memory, cases = PROFILES[args.profile]
    for total, width in cases:
        out = args.output.resolve() / f"{total}x{width}"
        out.mkdir(parents=True, exist_ok=True)
        with ExitStack() as stack:
            projects = {key: stack.enter_context(consumer("profile-", root)) for key, root in roots.items()}
            work, rows, commands = prepare(projects, revisions, total, width)
            samples = {}
            data["cases"].append(dict(classes=total, width=width, workload=work, artifacts=rows, trials=samples))
            for touched in sorted({1, min(32, total), total}):
                print(f"Profiling {touched} of {total} classes")
                trial = samples[str(touched)] = {}
                for mode, rounds in (("latency", latency), ("memory", memory)):
                    for i in range(rounds):
                        for engine, key in schedule(i):
                            values = trial.setdefault(engine, {}).setdefault(key, {}).setdefault(mode, [])
                            values.append(launch(commands[engine, key], total, width, touched, mode == "memory",
                                                 out / f"{engine}-{touched}-{key}-{mode}-{i}"))
            for (engine, key), (cp, _, _) in commands.items():
                verify_classpath(cp, rows[engine][key])
        for key, root in roots.items():
            verify_inputs(revisions[key], root)
        (args.output / "measurements.json").write_text(json.dumps(data, indent=2, allow_nan=False) + "\n")
    (args.output / "summary.md").write_text(report(data))


if __name__ == "__main__":
    main()
