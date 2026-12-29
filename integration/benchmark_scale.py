"""Measure compiler time, application footprint and cold use as the number of source files grows."""
import argparse
import json
import os
from pathlib import Path
import platform
import random
import re
import statistics
import subprocess
import time
from uuid import uuid4
from zipfile import ZipFile

import gradle_timing
from benchmark import API, JAVA, LEGACY_SERVICE, SERVICE, check_dependencies, cold, index_entries
from benchmark_forks import elapsed
from benchmark_inputs import ROOT, check_input, consumer, inputs, raw_json, resolved_jars, verified_sizes, verify_inputs
from benchmark_workload import compiler, dependencies
from scale_compilation import compilation, source_inventory

ENGINES = [*API, "reflektNarrow"]
SCALE_PROTOCOL = 1
WARMUPS = 5
OUTPUT = ROOT / "build" / "scale-results"


def model_source(name, edited=False):
    op = "-" if edited else "+"
    return (
        f"package perf\n\nclass {name}(val number: Int) {{\n"
        f"    fun plus(delta: Int = 7) = number {op} delta\n}}\n"
    )


def write_model(folder, name, edited=False):
    (folder / f"{name}.kt").write_text(model_source(name, edited))


def build(project, engine, clean, heap_mib, row, published, *, record_sources=False):
    case, timing = compile_model(project, engine, clean, heap_mib)
    # Only the application changes on an edit. Keep a single ordered dependency list for all trials.
    application, *jars = resolved_jars(case[0], "scale.jar")
    verified_sizes(jars, published)
    if row.setdefault("runtimeJars", jars) != jars:
        raise ValueError(f"Runtime classpath changed during {engine} builds")
    result = dict(timing, application=application)
    if not record_sources:
        result.pop("compilation", None)
    return case, result


def compile_model(project, engine, clean, heap_mib):
    version = compiler((project / "settings.gradle.kts").read_bytes())
    command = [ROOT / "gradlew", "-p", project, "--console=plain", "--no-build-cache",
               "-Pkotlin.incremental=true", "-Pkotlin.compiler.execution.strategy=in-process",
               "-Pkotlin.daemon.useFallbackStrategy=false", f"-Pcompiler={version}", f"-PscaleEngine={engine}"]
    if heap_mib is not None:
        command.append(f"-Dorg.gradle.jvmargs=-Xmx{heap_mib}m -Dfile.encoding=UTF-8")
    if clean:
        command.append(":scale:clean")
    events = gradle_timing.attach(command, project)
    reports = project / "build/reports/kotlin-build"
    previous = set(reports.glob("*.txt"))
    start = time.perf_counter()
    result = subprocess.run([*command, ":scale:scaleClasspath"], text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    wall = time.perf_counter() - start
    if result.returncode:
        raise RuntimeError(result.stdout)
    fresh = set(reports.glob("*.txt")) - previous
    if len(fresh) != 1:
        raise ValueError(f"Expected one fresh Kotlin build report for {engine}, got {len(fresh)}")
    report = fresh.pop().read_text()
    match = re.search(r"Task ':scale:compileKotlin' finished in ([0-9.]+) s", report)
    if not match or "> Task :scale:compileKotlin UP-TO-DATE" in result.stdout:
        raise RuntimeError(f"No compilation timing for {engine}\n{result.stdout}")
    evidence = compilation(report, version, source_inventory(project, engine) if clean else (), clean, engine=engine)
    cp = (project / "scale/build" / engine / "classpath.txt").read_text()
    expected = "1241" if clean else "1227"
    case = (cp, "perf.LaunchKt", "perf.Sample", expected)
    # Check that the exact artifact just timed also runs and picked up the source edit.
    subprocess.run([*JAVA, "-cp", *case], stdout=subprocess.DEVNULL, check=True)
    timing = {"wallMs": wall * 1000, "kotlinMs": float(match[1]) * 1000, "compilation": evidence}
    if events is not None:
        timing["gradle"] = gradle_timing.read(events)
    return case, timing


def provider_count(engine, count):
    if engine == "reflektNarrow":
        return 1
    return count if engine.startswith("reflekt") else 0


def footprint(cp, engine, count, *, allow_legacy=False):
    jar, *dependencies = map(Path, cp.split(os.pathsep))
    with ZipFile(jar) as archive:
        directories = [entry for service in (SERVICE, LEGACY_SERVICE) if service in archive.namelist()
                       for entry in archive.read(service).decode().splitlines()]
        index = index_entries(archive)
        providers = [entry for entry in index if re.fullmatch(r"perf/ReflektIndex_[0-9a-f]{24}\.class", entry.filename)]
        expected = provider_count(engine, count)
        if len(providers) != expected or bool(directories) != bool(expected):
            raise RuntimeError(f"{engine}: expected {expected} providers, got {len(providers)}")
        for directory in directories:
            archive.getinfo(directory.replace(".", "/") + ".class")
    jars = {path.name: path.stat().st_size for path in dependencies}
    check_dependencies(engine, jars, allow_legacy=allow_legacy)
    return {"jarBytes": jar.stat().st_size, "dependencies": jars, "providers": len(providers),
            "directories": len(directories),
            "indexCompressedBytes": sum(entry.compress_size for entry in index)}


def size_order(counts):
    order = list(counts)
    random.Random(42).shuffle(order)
    return order


def rounds(engines, warmups, repeats):
    order = list(engines)
    shuffle = random.Random(42)
    for trial in range(-warmups, repeats):
        shuffle.shuffle(order)
        yield trial, tuple(order)


def check_selection(output, pid):
    if not (output / f"codecache-{pid}.txt").is_file():
        raise ValueError(f"Missing Gradle daemon selection log for PID {pid}")


def measure(project, count, repeats, fresh, engines, heap_mib, published, *, output, pids, warmups):
    output.mkdir(parents=True)
    gradle_timing.configure_daemon(project, output, heap_mib)
    source = project / "scale/src/main/kotlin"
    for i in range(1, count):
        write_model(source, f"Extra{i}")
    results = {engine: dict(clean=[], incremental=[], warmup=dict(clean=[], incremental=[])) for engine in engines}
    cases = {}
    previous = 0
    for trial, order in rounds(engines, warmups, repeats):
        for engine in order:
            row = results[engine]
            target = row["warmup"] if trial < 0 else row
            for phase in ("clean", "incremental"):
                clean = phase == "clean"
                write_model(source, "Sample", not clean)
                # The per-size JVM arguments already include the heap and unique PID log destination.
                case, sample = build(project, engine, clean, None, row, published)
                gradle_timing.record_daemon(project, pids, count, sample)
                previous = gradle_timing.validate(sample, engine, clean, previous)
                if clean:
                    size = footprint(case[0], engine, count)
                    if row.setdefault("size", size) != size:
                        raise ValueError(f"Unstable build output for {count} classes and {engine}")
                else:
                    cases[engine] = case
                target[phase].append(sample)
            print(f"{count:>4} classes {engine:>13} PID {pids[count]} trial {trial}: Kotlin "
                  f"{target['clean'][-1]['kotlinMs']:.0f} ms clean, "
                  f"{target['incremental'][-1]['kotlinMs']:.0f} ms incremental, {size['jarBytes']} bytes")
    check_selection(output, pids[count])
    for engine, samples in cold(cases, fresh).items():
        results[engine]["cold"] = samples
    return results


def check_size(size, engine, count):
    index, directories, jar = (size.get(k) for k in ("indexCompressedBytes", "directories", "jarBytes"))
    expected = provider_count(engine, count)
    if (not all(type(n) is int for n in (index, directories, jar, size.get("providers")))
            or not 0 <= index < jar or directories < 0
            or (index > 0) != bool(expected) or (directories > 0) != bool(expected)
            or size["providers"] != expected):
        raise ValueError(f"Invalid index or control size for {engine} with {count} classes")


def check_application(sample, engine, phase, size, apps):
    app = sample.get("application")
    if (not isinstance(app, dict) or app.get("name") != "scale.jar" or verified_sizes([app], {})["scale.jar"] <= 0
            or (phase == "clean" and app["bytes"] != size["jarBytes"])
            or apps.setdefault(phase, app) != app):
        raise ValueError(f"Missing or inconsistent {engine} {phase} application")
    if len(apps) == 2 and apps["clean"]["sha256"] == apps["incremental"]["sha256"]:
        raise ValueError(f"Source edit did not change the {engine} application")


def check_trials(row, engine, count):
    def series(samples, length):
        return isinstance(samples, list) and len(samples) == length and all(isinstance(s, dict) for s in samples)

    if (not isinstance(row, dict) or not isinstance(row.get("warmup"), dict) or not series(row.get("cold"), 11)
            or any(not series(row["warmup"].get(phase), WARMUPS) or not series(row.get(phase), 5)
                   for phase in ("clean", "incremental"))):
        raise ValueError("Missing or repeated scale warmup, measured build or fresh JVM")
    size = row.get("size")
    if not isinstance(size, dict):
        raise ValueError(f"Missing footprint for {engine}")
    check_size(size, engine, count)
    apps = {}
    for part in (row["warmup"], row):
        for phase in ("clean", "incremental"):
            for sample in part[phase]:
                check_application(sample, engine, phase, size, apps)
    for sample in row["cold"]:
        elapsed(sample)


def validate_standard(data, folder, *, large=False):
    """Replay the execution order, including the excluded pairs, before publishing a scale curve."""
    if large:
        counts, expected, heap = [1000, 10000], ["full", "reflekt", "reflektNarrow"], 8192
    else:
        counts, expected, heap = [1, 100, 500], ENGINES, None
    protocol, run = data.get("scaleProtocol"), data.get("scaleRun")
    sizes, engines = data.get("classes"), data.get("engines")
    if (type(protocol) is not int or protocol != SCALE_PROTOCOL or not isinstance(run, str)
            or not re.fullmatch("[a-f0-9]{32}", run) or type(data.get("warmups")) is not int
            or data["warmups"] != WARMUPS or not isinstance(sizes, list) or not all(type(n) is int for n in sizes)
            or sorted(sizes) != counts or not isinstance(data.get("results"), dict)
            or set(data["results"]) != set(map(str, sizes)) or data.get("heapMiB") != heap
            or not isinstance(engines, list) or not all(isinstance(e, str) for e in engines)
            or sorted(engines) != sorted(expected)):
        raise ValueError("Invalid standard scale protocol, class counts, engines or warmups")
    if "classpathProtocol" not in data:
        raise ValueError("Missing scale classpath protocol")
    pids, classpaths = {}, {}
    work = dict(kotlin=compiler((ROOT / "integration/settings.gradle.kts").read_bytes()))
    previous = 0
    for count in size_order(sizes):
        group = data["results"][str(count)]
        if not isinstance(group, dict) or set(group) != set(engines):
            raise ValueError("Incomplete scale configurations")
        for engine, row in group.items():
            check_trials(row, engine, count)
            dependencies(work, row, data)
            check_dependencies(engine, row["size"]["dependencies"])
            if classpaths.setdefault(engine, row["runtimeJars"]) != row["runtimeJars"]:
                raise ValueError(f"Different dependencies across {engine} sizes")
        for trial, order in rounds(engines, WARMUPS, 5):
            for engine in order:
                row = group[engine]
                for phase in ("clean", "incremental"):
                    sample = row["warmup"][phase][trial + WARMUPS] if trial < 0 else row[phase][trial]
                    previous = gradle_timing.validate(sample, engine, phase == "clean", previous)
                    gradle_timing.check_daemons(pids, count, sample["daemon"])
        check_selection(folder / run / str(count), pids[count])
    if (folder / "summary.md").read_text() != summary(data):
        raise ValueError("Scale summary differs from recorded measurements")


def replay(folder, after, *, large=False):
    data = raw_json(folder / "measurements.json")
    check_input(data, "after", after)
    if (not re.match(r'^openjdk version "17\.[^"]+"', data["java"]) or not data["platform"].strip()
            or not re.search(r"^Model name:[ \t]+\S", (folder / "cpu.txt").read_text(), re.M)):
        raise ValueError("Missing or unsupported scale JVM or host")
    validate_standard(data, folder, large=large)
    return data


def summary(data):
    lines = ["# Kotlin build and first use", "",
             f"Commit `{data['revision']}`. Medians after {data['warmups']} excluded pairs per engine and size.",
             "Each size uses a separate Gradle daemon. Timing pairs show clean / one-file edit in milliseconds.", "",
             "| Classes | PID | Engine | Kotlin | Gradle wall | Outside compileKotlin | indexReflekt | App KiB | First use ms |",
             "| ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
    if data["dirty"]:
        lines[2:2] = ["Local changes were present. This run cannot be published.", ""]
    for count, results in data["results"].items():
        for engine, values in results.items():
            def pair(metric):
                return " / ".join(f"{statistics.median(map(metric, values[phase])):.0f}"
                                  for phase in ("clean", "incremental"))

            first = statistics.median(s["firstUseMs"] for s in values["cold"])
            index = pair(lambda s: gradle_timing.duration(s, "indexReflekt")) if engine.startswith("reflekt") else "—"
            lines.append(f"| {count} | {values['clean'][0]['daemon']} | {engine} | {pair(lambda s: s['kotlinMs'])} | "
                         f"{pair(lambda s: s['wallMs'])} | {pair(gradle_timing.outside)} | {index} | "
                         f"{values['size']['jarBytes'] / 1024:.1f} | {first:.1f} |")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classes", nargs="+", type=int, default=[1, 100, 500])
    parser.add_argument("--engines", nargs="+", choices=ENGINES, default=ENGINES)
    parser.add_argument("--warmups", type=int, default=WARMUPS, help="Excluded pairs per size and engine")
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument("--cold", type=int, default=11)
    parser.add_argument("--heap-mib", type=int, help="Override the Gradle and in-process compiler heap")
    parser.add_argument("--replay", type=Path, help="Check an archived standard scale run without building")
    parser.add_argument("--after", help="Full checkout SHA recorded by the workflow")
    parser.add_argument("--large", action="store_true", help="Replay the 1000 and 10000 class workloads")
    args = parser.parse_args()
    if args.replay is not None:
        if not args.after:
            parser.error("--replay requires --after")
        replay(args.replay, args.after, large=args.large)
        return
    if args.after or args.large:
        parser.error("--after and --large are for replay only")
    if args.heap_mib is not None and args.heap_mib < 1:
        parser.error("Heap size must be positive")
    if min(*args.classes, args.repeats, args.cold, args.warmups) < 1:
        parser.error("All counts must be positive")
    if len(set(args.classes)) != len(args.classes) or len(set(args.engines)) != len(args.engines):
        parser.error("Specify each class count and engine once")
    OUTPUT.mkdir(parents=True, exist_ok=True)
    pids = {}
    run = uuid4().hex
    data = {**inputs(), "heapMiB": args.heap_mib, "scaleProtocol": SCALE_PROTOCOL, "scaleRun": run,
            "classes": args.classes, "engines": args.engines, "warmups": args.warmups,
            "java": subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
            "platform": f"{platform.system()} {platform.machine()}", "results": {}}
    for count in size_order(args.classes):
        with consumer("scale-") as project:
            results = measure(project, count, args.repeats, args.cold, args.engines, args.heap_mib, data["published"],
                              output=OUTPUT / run / str(count), pids=pids, warmups=args.warmups)
        verify_inputs(data)
        data["results"][str(count)] = results
        (OUTPUT / "measurements.json").write_text(json.dumps(data, indent=2) + "\n")
        (OUTPUT / "summary.md").write_text(summary(data))


if __name__ == "__main__":
    main()
