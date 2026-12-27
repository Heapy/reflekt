"""Sample the in-process Gradle + K2 JVM in separate, non-timing builds of the scale fixture."""
import argparse
import json
from pathlib import Path
import platform
import random
import re
import shutil
from statistics import median
import subprocess
import time

from benchmark_inputs import (CLASSPATH_PROTOCOL, ROOT, consumer, inputs, published_inputs, resolved_jars,
                              verified_sizes, verify_inputs)
from benchmark_pair import check_daemons
from benchmark_scale import JAVA, footprint, write_model
from benchmark_workload import compiler, dependencies, require_same, workload
from compare_budgets import median_margin

ENGINES = {"full": "full", "indexed": "reflekt", "narrow": "reflektNarrow"}
SAMPLE = "scale/src/main/kotlin/Sample.kt"
SAMPLE_PAUSE_MS = 10


def compilation(report, kotlin, inventory, clean):
    """Check the compiler that actually ran and the complete file set, including duplicate iterations."""
    classpaths = re.findall(r"^  \[KOTLIN] Kotlin compiler classpath: (.+)$", report, re.MULTILINE)
    versions = re.findall(r"/kotlin-compiler-embeddable-([^\s/:]+)\.jar(?:$|:)", "\n".join(classpaths))
    strategy = re.findall(r"^  Finished executing kotlin compiler using (\S+) strategy$", report, re.MULTILINE)
    if (report.count("Task ':scale:compileKotlin' finished in") != 1 or len(classpaths) != 1
            or versions != [kotlin] or strategy != ["IN_PROCESS"]):
        raise ValueError(f"Expected a single in-process compile of :scale with Kotlin {kotlin}, got {versions} {strategy}")
    apps = re.findall(r"^  Kotlin compiler args: .*?-classpath (.+?)(?= -|$)", report, re.MULTILINE)
    if len(apps) != 1:
        raise ValueError("Missing or repeated application compile classpath")
    for dependency in ("kotlin-stdlib", "kotlin-reflect"):
        actual = re.findall(rf"/{dependency}-([0-9][^/: ]*)\.jar(?:$|:)", apps[0])
        if actual != [kotlin]:
            raise ValueError(f"Expected {dependency} {kotlin} on the compile classpath, got {actual}")
    rows = re.findall(r"^    (\S+\.kt)(?: <- (.*))?$", report, re.MULTILINE)
    files = sorted(name for name, _ in rows)
    rebuilds = re.findall(r"^  Non-incremental compilation will be performed: (.+)$", report, re.MULTILINE)
    edits = report.count("Incremental compilation completed")
    if report.count("Non-incremental compilation") != len(rebuilds) or report.count("Source changes:") != 1:
        raise ValueError("Inconsistent Kotlin compilation report")
    if clean:
        if len(rebuilds) != 1 or edits or "Source changes: Unknown" not in report or files != sorted(inventory):
            raise ValueError(f"Expected clean compilation of the whole inventory, got {rebuilds} {files}")
        reason = rebuilds[0]
    else:
        changes = re.findall(r"^  Source changes: Known\(modified=\[(.*)], removed=\[], forDependencies=false\)$",
                             report, re.MULTILINE)
        if (rebuilds or edits != 1 or files != [SAMPLE] or not rows[0][1] or len(changes) != 1
                or not changes[0].endswith("/" + SAMPLE) or ", " in changes[0]):
            raise ValueError(f"Expected an incremental Sample.kt edit only, got {rebuilds} {rows} {changes}")
        reason = rows[0][1]
    return {"files": files, "reason": reason}


def rss_kib(text, system):
    # VmHWM is process-lifetime data. Reusing it for the edit would also count the clean build.
    pattern = r"^VmRSS:[ \t]+(\d+) kB$" if system == "Linux" else r"\A\s*(\d+)\s*\Z"
    values = re.findall(pattern, text, re.MULTILINE)
    if len(values) != 1 or int(values[0]) <= 0:
        raise ValueError(f"No unique positive RSS for the {system} compiler JVM")
    return int(values[0])


def rss_bytes(pid, system):
    if system == "Linux":
        raw = Path(f"/proc/{pid}/status").read_text()
    else:
        raw = subprocess.check_output(["/bin/ps", "-o", "rss=", "-p", str(pid)], text=True, timeout=5)
    return 1024 * rss_kib(raw, system)


def memory(before, after, retained, samples, gc_log):
    readings = (before, after, retained)
    if len({(event["pid"], event["started"]) for event in readings}) != 1:
        raise ValueError("The compiler JVM changed during a task")
    for event in readings:
        if min(event["heapUsedBytes"], event["nonHeapUsedBytes"]) <= 0:
            raise ValueError("Missing used heap or non-heap bytes")
    if (not 0 <= before["gcCount"] <= after["gcCount"] < retained["gcCount"] or "System.gc()" not in gc_log
            or not 0 <= before["gcTimeMs"] <= after["gcTimeMs"] <= retained["gcTimeMs"]):
        raise ValueError("Missing GC evidence for this task")
    if len(samples) < 2 or min(samples) <= 0:
        raise ValueError("Missing or invalid RSS samples")
    return {"before": before, "after": after, "retained": retained,
            "peakRssBytes": max(samples), "sampleCount": len(samples)}


def collect(command, project, folder, system):
    """Acknowledge both boundaries so even a short compile has RSS samples before the forced GC."""
    probe = project / "build/memory-probe"
    if probe.exists():
        raise ValueError("Stale JVM probe directory")
    deadline = time.monotonic() + 1800

    def pending(name):
        if (probe / (name + ".json")).is_file():
            return False
        if process.poll() is not None or time.monotonic() > deadline:
            raise RuntimeError(f"No {name} reading, see {folder / 'gradle.log'}")
        return True

    with (folder / "gradle.log").open("w") as log, subprocess.Popen(
            command, stdout=log, stderr=subprocess.STDOUT) as process:
        try:
            while pending("before"):
                time.sleep(0.02)
            before = json.loads((probe / "before.json").read_text())
            pid = before["pid"]
            if type(pid) is not int or pid <= 0:
                raise ValueError("Invalid Gradle PID")
            gc_file = folder.parent / f"gc-{pid}.log"
            offset = gc_file.stat().st_size
            samples = [rss_bytes(pid, system)]
            (probe / "before.ack").touch()
            while pending("after"):
                time.sleep(SAMPLE_PAUSE_MS / 1000)
                samples.append(rss_bytes(pid, system))
            samples.append(rss_bytes(pid, system))
            (probe / "after.ack").touch()
            if process.wait(timeout=300):
                raise RuntimeError(f"Build failed, see {folder / 'gradle.log'}")
        finally:
            if process.poll() is None:
                for name in ("before", "after"):
                    if probe.is_dir():
                        (probe / (name + ".ack")).touch()
                process.terminate()
    with gc_file.open("rb") as stream:
        stream.seek(offset)
        gc_log = stream.read().decode()
    (folder / "rss-bytes.json").write_text(json.dumps(samples) + "\n")
    after, retained = (json.loads((probe / (event + ".json")).read_text()) for event in ("after", "retained"))
    shutil.move(probe, folder / "probe")
    return memory(before, after, retained, samples, gc_log)


def run_engine(project, engine, folder, args, data, pids):
    folder.mkdir()
    source = project / "scale/src/main/kotlin"
    for i in range(1, args.classes):
        write_model(source, f"Extra{i}")
    # As in benchmark_pair, a unique GC log selects an isolated daemon without stopping unrelated builds.
    command = [ROOT / "gradlew", "-p", project, "--init-script", ROOT / "integration/scale/compiler-memory.gradle",
               "--console=plain", "--warning-mode=fail", "--no-build-cache", "--no-configuration-cache",
               "--max-workers=1", "-Pkotlin.incremental=true", "-Pkotlin.compiler.execution.strategy=in-process",
               "-Pkotlin.daemon.useFallbackStrategy=false", f"-Pcompiler={args.kotlin}", f"-PscaleEngine={engine}",
               "-Dorg.gradle.daemon.idletimeout=60000",
               f"-Dorg.gradle.jvmargs=-Xmx{args.heap_mib}m -Dfile.encoding=UTF-8 -XX:ReservedCodeCacheSize=512m "
               f'-XX:-DisableExplicitGC -XX:-ExplicitGCInvokesConcurrent "-Xlog:gc=info:file={folder}/gc-%p.log"']
    row = {}
    reports = project / "build/reports/kotlin-build"
    for phase in ("clean", "incremental"):
        clean = phase == "clean"
        write_model(source, "Sample", not clean)
        current = folder / phase
        current.mkdir()
        sources = workload(project, "scale")
        sources["kotlin"] = args.kotlin
        if data["sources"].setdefault(phase, sources) != sources:
            raise ValueError(f"{engine} compiled different sources for {phase}")
        if list(reports.glob("*.txt")):
            raise ValueError(f"Stale Kotlin report for {engine} {phase}")
        tasks = [":scale:clean", ":scale:scaleClasspath"] if clean else [":scale:scaleClasspath"]
        measured = collect([*command, *tasks], project, current, data["system"])
        jvm = measured["before"]
        check_daemons(pids, folder, (jvm["pid"], jvm["started"]))
        if data.setdefault("jvm", jvm["jvm"]) != jvm["jvm"]:
            raise ValueError("Gradle, Java or JVM configuration changed")
        report, = reports.glob("*.txt")
        report = Path(shutil.move(report, current / "kotlin.txt"))
        inventory = [str(file.relative_to(project)) for group in ("main", "full")
                     for file in (project / "scale/src" / group).rglob("*.kt")]
        measured.update(compilation(report.read_text(), args.kotlin, inventory, clean))
        cp = (project / "scale/build" / engine / "classpath.txt").read_text()
        application, *jars = resolved_jars(cp, "scale.jar")
        verified_sizes(jars, data["published"])
        if row.setdefault("runtimeJars", jars) != jars:
            raise ValueError("Runtime JARs changed during the edit")
        subprocess.run([*JAVA, "-cp", cp, "perf.LaunchKt", "perf.Sample", "1241" if clean else "1227"],
                       stdout=subprocess.DEVNULL, check=True)
        sizes = footprint(cp, engine, args.classes, allow_legacy="runtime" in data["published"])
        row[phase] = dict(measured, application=application, size=sizes)
        print(f"{engine} {phase}: files={len(measured['files'])}, RSS samples={measured['sampleCount']}", flush=True)
    if row["clean"]["application"] == row["incremental"]["application"]:
        raise ValueError("Sample.kt edit did not change the application JAR")
    return row


def schedule(trial):
    labels = list(ENGINES)
    random.Random(731 + trial).shuffle(labels)
    order = ("after", "before") if trial % 2 else ("before", "after")
    return [(label, side) for label in labels for side in order]


def same_settings(pair):
    fields = ("system", "architecture", "kotlin", "classes", "heapMiB", "jvm", "sources", "samplePauseMs")
    return require_same({key: {k: info[k] for k in fields} for key, info in pair.items()})


def comparison(a, b):
    return median(a), median(b), median_margin(a, b, 1, paired=True)


def report(rounds):
    info = rounds[0]["after"]
    lines = ["# Gradle and in-process compiler memory", "",
             f"Kotlin {info['kotlin']} · {info['classes']} classes · paired rounds with fresh daemons {len(rounds)}",
             f"`{rounds[0]['before']['revision']}` → `{info['revision']}`",
             "", "Peak RSS is the largest sample between task entry and exit. It excludes the forced GC. "
             "Live heap and non-heap are JVM-wide observations after that GC. Both clean and incremental "
             "tasks share a daemon within a round. Intervals resample complete pairs. Use separate builds to measure time.",
             "", "| Model | Task | Metric, MiB | Before | After | Δ 95% |",
             "| --- | --- | --- | ---: | ---: | --- |"]
    for label in ENGINES:
        for phase in ("clean", "incremental"):
            for name, value in (("Peak RSS", lambda x: x["peakRssBytes"]),
                                ("Live heap", lambda x: x["retained"]["heapUsedBytes"]),
                                ("Non-heap", lambda x: x["retained"]["nonHeapUsedBytes"])):
                a, b, ci = comparison(*([value(r[side]["results"][label][phase]) / 1048576 for r in rounds]
                                        for side in ("before", "after")))
                delta = "–" if ci is None else f"{ci[0]:+.2f} … {ci[1]:+.2f}"
                lines.append(f"| {label} | {phase} | {name} | {a:.2f} | {b:.2f} | {delta} |")
    return "\n".join(lines) + "\n"


def description(info, args):
    return dict(info, classes=args.classes, kotlin=args.kotlin, heapMiB=args.heap_mib, system=platform.system(),
                architecture=platform.machine(), sources={}, results={}, samplePauseMs=SAMPLE_PAUSE_MS,
                rssSource="/proc/<pid>/status VmRSS" if platform.system() == "Linux" else "ps -o rss=",
                scope="Gradle and in-process K2, sampled task RSS before explicit GC, whole-JVM retained bytes")


def paired(args, output):
    roots = {"before": args.baseline.resolve(), "after": ROOT}
    versions = {key: inputs(root) for key, root in roots.items()}
    if args.rounds > 1 and any(info["dirty"] for info in versions.values()):
        raise ValueError("Use clean checkouts for repeated comparisons")
    rounds, pids = [], {}
    for index in range(args.rounds):
        pair = {key: description(info, args) for key, info in versions.items()}
        for label, key in schedule(index):
            folder = output / str(index) / key
            folder.mkdir(parents=True, exist_ok=True)
            print(f"Round {index + 1} · {key} {label}", flush=True)
            data = pair[key]
            with consumer("memory-", roots[key]) as project:
                data["results"][label] = run_engine(project, ENGINES[label], folder / label, args, data, pids)
        settings = same_settings(pair)
        if rounds:
            require_same({"before": same_settings(rounds[0]), "after": settings})
        for label in ENGINES:
            for phase in ("clean", "incremental"):
                classpaths = {}
                for key, data in pair.items():
                    row = data["results"][label]
                    artifact = dict(row[phase], runtimeJars=row["runtimeJars"])
                    classpaths[key] = dependencies(settings["sources"][phase], artifact, data)
                require_same(classpaths)
        for key, root in roots.items():
            verify_inputs(versions[key], root)
        rounds.append(pair)
        (output / "measurements.json").write_text(json.dumps(rounds, indent=2) + "\n")
    (output / "summary.md").write_text(report(rounds))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classes", type=int, default=3)
    parser.add_argument("--kotlin", default=compiler((ROOT / "integration/settings.gradle.kts").read_bytes()))
    parser.add_argument("--heap-mib", type=int, default=2048)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--rounds", type=int, default=1)
    parser.add_argument("--output", type=Path, default=ROOT / "build/compiler-memory")
    args = parser.parse_args()
    if min(args.classes, args.heap_mib, args.rounds) <= 0 or platform.system() not in ("Linux", "Darwin"):
        parser.error("Use positive counts on Linux or macOS")
    if args.rounds != 1 and not args.baseline:
        parser.error("--rounds requires --baseline")
    output = args.output.resolve()
    output.mkdir(parents=True)
    if args.baseline:
        return paired(args, output)
    checkout = (ROOT / ".git").exists()
    info = inputs() if checkout else dict(
        published=published_inputs(), classpathProtocol=CLASSPATH_PROTOCOL, revision=None, dirty=None)
    data = description(info, args)
    pids = {}
    for label, engine in ENGINES.items():
        with consumer("memory-") as project:
            data["results"][label] = run_engine(project, engine, output / label, args, data, pids)
    if checkout:
        verify_inputs(info)
    elif data["published"] != published_inputs():
        raise RuntimeError("Published binaries changed")
    (output / "measurements.json").write_text(json.dumps(data, indent=2) + "\n")


if __name__ == "__main__":
    main()
