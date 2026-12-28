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
from zipfile import ZipFile

import gradle_timing
from benchmark import API, JAVA, LEGACY_SERVICE, SERVICE, check_dependencies, cold, index_entries
from benchmark_inputs import ROOT, consumer, inputs, resolved_jars, verified_sizes, verify_inputs
from benchmark_workload import compiler
from scale_compilation import compilation, source_inventory

ENGINES = [*API, "reflektNarrow"]
OUTPUT = ROOT / "build" / "scale-results"


def write_model(folder, name, edited=False):
    op = "-" if edited else "+"
    (folder / f"{name}.kt").write_text(
        f"package perf\n\nclass {name}(val number: Int) {{\n"
        f"    fun plus(delta: Int = 7) = number {op} delta\n}}\n"
    )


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


def footprint(cp, engine, count, *, allow_legacy=False):
    jar, *dependencies = map(Path, cp.split(os.pathsep))
    with ZipFile(jar) as archive:
        directories = [entry for service in (SERVICE, LEGACY_SERVICE) if service in archive.namelist()
                       for entry in archive.read(service).decode().splitlines()]
        index = index_entries(archive)
        providers = [entry for entry in index if re.fullmatch(r"perf/ReflektIndex_[0-9a-f]{24}\.class", entry.filename)]
        expected = 1 if engine == "reflektNarrow" else count if engine.startswith("reflekt") else 0
        if len(providers) != expected or bool(directories) != bool(expected):
            raise RuntimeError(f"{engine}: expected {expected} providers, got {len(providers)}")
        for directory in directories:
            archive.getinfo(directory.replace(".", "/") + ".class")
    jars = {path.name: path.stat().st_size for path in dependencies}
    check_dependencies(engine, jars, allow_legacy=allow_legacy)
    return {"jarBytes": jar.stat().st_size, "dependencies": jars, "providers": len(providers),
            "directories": len(directories),
            "indexCompressedBytes": sum(entry.compress_size for entry in index)}


def measure(project, count, repeats, fresh, engines, heap_mib, published):
    source = project / "scale/src/main/kotlin"
    for i in range(1, count):
        write_model(source, f"Extra{i}")
    order = list(engines)
    shuffle = random.Random(42)
    results = {engine: {"clean": [], "incremental": []} for engine in order}
    cases = {}
    for trial in range(repeats + 1):
        shuffle.shuffle(order)
        for engine in order:
            write_model(source, "Sample")
            baseline, clean = build(project, engine, True, heap_mib, results[engine], published)
            size = footprint(baseline[0], engine, count)
            write_model(source, "Sample", True)
            cases[engine], delta = build(project, engine, False, heap_mib, results[engine], published)
            print(f"{count:>4} classes {engine:>13} trial {trial}: Kotlin {clean['kotlinMs']:.0f} ms clean, "
                  f"{delta['kotlinMs']:.0f} ms incremental, {size['jarBytes']} bytes")
            if trial:
                results[engine]["clean"].append(clean)
                results[engine]["incremental"].append(delta)
                results[engine]["size"] = size
    for engine, samples in cold(cases, fresh).items():
        results[engine]["cold"] = samples
    return results


def summary(data):
    lines = ["# Kotlin build and first use", "",
             f"Commit `{data['revision']}`. Medians after one excluded build pair per configuration.", "",
             "| Classes | Engine | Clean Kotlin (ms) | Incremental Kotlin (ms) | App JAR (KiB) | First use (ms) |",
             "| ---: | --- | ---: | ---: | ---: | ---: |"]
    if data["dirty"]:
        lines[2:2] = ["Local changes were present. This run cannot be published.", ""]
    for count, results in data["results"].items():
        for engine, values in results.items():
            clean, delta = [statistics.median(s["kotlinMs"] for s in values[mode])
                            for mode in ("clean", "incremental")]
            first = statistics.median(s["firstUseMs"] for s in values["cold"])
            lines.append(f"| {count} | {engine} | {clean:.0f} | {delta:.0f} | "
                         f"{values['size']['jarBytes'] / 1024:.1f} | {first:.1f} |")
    (OUTPUT / "summary.md").write_text("\n".join(lines) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classes", nargs="+", type=int, default=[1, 100, 500])
    parser.add_argument("--engines", nargs="+", choices=ENGINES, default=ENGINES)
    parser.add_argument("--repeats", type=int, default=5)
    parser.add_argument("--cold", type=int, default=11)
    parser.add_argument("--heap-mib", type=int, help="Override the Gradle and in-process compiler heap")
    args = parser.parse_args()
    if args.heap_mib is not None and args.heap_mib < 1:
        parser.error("Heap size must be positive")
    if min(*args.classes, args.repeats, args.cold) < 1:
        parser.error("All counts must be positive")
    OUTPUT.mkdir(parents=True, exist_ok=True)
    data = {**inputs(), "heapMiB": args.heap_mib,
            "java": subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
            "platform": f"{platform.system()} {platform.machine()}", "results": {}}
    for count in args.classes:
        with consumer("scale-") as project:
            results = measure(project, count, args.repeats, args.cold, args.engines, args.heap_mib, data["published"])
        verify_inputs(data)
        data["results"][str(count)] = results
        (OUTPUT / "measurements.json").write_text(json.dumps(data, indent=2) + "\n")
        summary(data)


if __name__ == "__main__":
    main()
