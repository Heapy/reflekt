"""Sample Gradle and K2 together or in separate daemons outside timing runs."""
import argparse
import hashlib
import json
from pathlib import Path
import platform
import random
import re
import shutil
from statistics import median
import subprocess
import time

import compiler_rss
from benchmark_inputs import (CLASSPATH_PROTOCOL, ROOT, consumer, inputs, published_inputs, resolved_jars,
                              verified_sizes, verify_inputs)
from benchmark_pair import check_daemons
from benchmark_scale import JAVA, footprint, write_model
from benchmark_workload import compiler, dependencies, require_same, workload
from compare_budgets import median_margin
from compiler_daemon import daemon_identity, daemon_peak, daemon_pid, log_option
from compiler_rss import SAMPLE_PAUSE_MS
from scale_compilation import compilation, source_inventory

ENGINES = {"full": "full", "indexed": "reflekt", "narrow": "reflektNarrow"}
PROFILES = {"standard": (1000, 6), "quick": (32, 2), "smoke": (3, 1)}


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


def memory(before, after, retained, samples, gc_log, *, system=None, legacy=False):
    readings = (before, after, retained)
    counters = ("pid", "started", "heapUsedBytes", "nonHeapUsedBytes", "gcCount", "gcTimeMs")
    if any(type(event.get(key)) is not int for event in readings for key in counters):
        raise ValueError("Invalid process identity or memory counter")
    if len({(event["pid"], event["started"]) for event in readings}) != 1:
        raise ValueError("The compiler JVM changed during a task")
    for event in readings:
        if min(event["pid"], event["started"], event["heapUsedBytes"], event["nonHeapUsedBytes"]) <= 0:
            raise ValueError("Missing process or used memory")
    if (not 0 <= before["gcCount"] <= after["gcCount"] < retained["gcCount"]
            or not re.search(r"\bGC\(\d+\) Pause Full \(System\.gc\(\)\)", gc_log)
            or not 0 <= before["gcTimeMs"] <= after["gcTimeMs"] <= retained["gcTimeMs"]):
        raise ValueError("Missing GC evidence for this task")
    rss = compiler_rss.peak(samples, before["pid"], system, legacy=legacy)
    return dict(before=before, after=after, retained=retained, **rss)


def task_digest(folder, gc):
    """Include all RSS readings, including those which do not determine the peak."""
    digest = hashlib.sha256(gc)
    for path in sorted(folder.rglob("*")):
        if path.is_file():
            digest.update(path.relative_to(folder).as_posix().encode() + b"\0")
            digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def collect(command, project, folder, system, *, daemon=False):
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
            samples, compiler_samples = [], []
            first_poll = None
            compiler_pid = daemon_pid(folder.parent, pid) if daemon else None
            if daemon and (folder.name == "clean") != (compiler_pid is None):
                raise ValueError("Expected a fresh compiler for clean and the same daemon for the edit")

            def reading(process_id):
                size = rss_bytes(process_id, system)
                return dict(atNs=time.monotonic_ns(), bytes=size)

            def sample():
                nonlocal compiler_pid, first_poll
                samples.append(reading(pid))
                if daemon:
                    compiler_pid = compiler_pid or daemon_pid(folder.parent, pid)
                    if compiler_pid:
                        if first_poll is None:
                            first_poll = len(samples) - 1
                        compiler_samples.append(reading(compiler_pid))

            sample()
            released = time.monotonic_ns()
            (probe / "before.ack").touch()
            while pending("after"):
                time.sleep(SAMPLE_PAUSE_MS / 1000)
                sample()
            completed = time.monotonic_ns()
            sample()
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
        gc = stream.read()
    trace = dict(pid=pid, releasedNs=released, completedNs=completed, samples=samples)
    (folder / "rss-bytes.json").write_text(json.dumps(trace) + "\n")
    if daemon:
        compiler_trace = dict(trace, pid=compiler_pid, firstPoll=first_poll, samples=compiler_samples)
        (folder / "compiler-rss-bytes.json").write_text(json.dumps(compiler_trace) + "\n")
    after, retained = (json.loads((probe / (event + ".json")).read_text()) for event in ("after", "retained"))
    shutil.move(probe, folder / "probe")
    result = memory(before, after, retained, trace, gc.decode(), system=system)
    result["gcRange"] = [offset, offset + len(gc)]
    if daemon:
        result["compiler"] = daemon_peak(folder.parent, pid, compiler_pid, compiler_trace, system=system,
                                         gradle=trace, clean=folder.name == "clean")
    return result, gc


def run_engine(project, engine, folder, args, data, pids):
    folder.mkdir()
    source = project / "scale/src/main/kotlin"
    for i in range(1, args.classes):
        write_model(source, f"Extra{i}")
    strategy = "daemon" if args.daemon else "in-process"
    # As in benchmark_pair, a unique GC log selects an isolated daemon without stopping unrelated builds.
    command = [ROOT / "gradlew", "-p", project, "--init-script", ROOT / "integration/scale/compiler-memory.gradle",
               "--console=plain", "--warning-mode=fail", "--no-build-cache", "--no-configuration-cache",
               "--max-workers=1", "-Pkotlin.incremental=true", f"-Pkotlin.compiler.execution.strategy={strategy}",
               "-Pkotlin.daemon.useFallbackStrategy=false", f"-Pcompiler={args.kotlin}", f"-PscaleEngine={engine}",
               "-Dorg.gradle.daemon.idletimeout=60000",
               f"-Dorg.gradle.jvmargs=-Xmx{args.heap_mib}m -Dfile.encoding=UTF-8 -XX:ReservedCodeCacheSize=512m "
               f'-XX:-DisableExplicitGC -XX:-ExplicitGCInvokesConcurrent "-Xlog:gc=info:file={folder}/gc-%p.log"']
    if args.daemon:
        # A compiler can reuse another build's daemon regardless of its logging flags.
        # Isolate discovery too, without stopping any other Gradle or Kotlin process.
        (folder / "instance").mkdir()
        command[-1] += f' "-Dkotlin.daemon.options=runFilesPath={folder}/instance,autoshutdownIdleSeconds=45"'
        command.append(f"-Pkotlin.daemon.jvmargs=-Xmx{args.heap_mib}m {log_option(folder)}")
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
        measured, gc = collect([*command, *tasks], project, current, data["system"], daemon=args.daemon)
        jvm = measured["before"]
        check_daemons(pids, folder, (jvm["pid"], jvm["started"]))
        if data.setdefault("jvm", jvm["jvm"]) != jvm["jvm"]:
            raise ValueError("Gradle, Java or JVM configuration changed")
        report, = reports.glob("*.txt")
        report = Path(shutil.move(report, current / "kotlin.txt"))
        text = report.read_text()
        measured.update(compilation(text, args.kotlin, source_inventory(project, engine), clean,
                                    engine=engine, daemon_project=project if args.daemon else None))
        if args.daemon:
            process = measured["compiler"]
            marker, settings = daemon_identity(text, folder, process["pid"], args.heap_mib, clean)
            # The daemon removes its own marker on exit, before Actions archives the results.
            shutil.copyfile(folder / "instance" / marker, current / "probe" / marker)
            process["runFile"] = marker
            if not clean and any(process[k] != row["clean"]["compiler"][k] for k in ("pid", "runFile")):
                raise ValueError("Kotlin daemon changed during the edit")
            if (data.setdefault("compilerJvm", settings) != settings
                    or settings["Version"].split()[0] != jvm["jvm"]["java"]):
                raise ValueError("Kotlin compiler JVM or JDK changed")
        cp = (project / "scale/build" / engine / "classpath.txt").read_text()
        application, *jars = resolved_jars(cp, "scale.jar")
        verified_sizes(jars, data["published"])
        if row.setdefault("runtimeJars", jars) != jars:
            raise ValueError("Runtime JARs changed during the edit")
        subprocess.run([*JAVA, "-cp", cp, "perf.LaunchKt", "perf.Sample", "1241" if clean else "1227"],
                       stdout=subprocess.DEVNULL, check=True)
        sizes = footprint(cp, engine, args.classes, allow_legacy="runtime" in data["published"])
        row[phase] = dict(measured, application=application, size=sizes, rawSha256=task_digest(current, gc))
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
    if any("rssProtocol" in info for info in pair.values()):
        if not all("rssProtocol" in info for info in pair.values()):
            raise ValueError("Cannot compare timed and legacy RSS samples")
        fields += ("rssProtocol",)
    if any("compilerJvm" in info for info in pair.values()):
        if not all("compilerJvm" in info for info in pair.values()):
            raise ValueError("Cannot compare in-process compilation with a separate Kotlin daemon")
        fields += ("compilerJvm",)
    return require_same({key: {k: info[k] for k in fields} for key, info in pair.items()})


def comparison(a, b):
    return median(a), median(b), median_margin(a, b, 1, paired=True)


def report(rounds, *, observations=None):
    info = rounds[0]["after"]
    daemon = "compilerJvm" in info
    title = "Separate Gradle and Kotlin daemon memory" if daemon else "Gradle and in-process compiler memory"
    mib = 1024 ** 2
    metrics = [("Gradle peak RSS" if daemon else "Peak RSS", "MiB", lambda x: x["peakRssBytes"] / mib),
               ("Live heap", "MiB", lambda x: x["retained"]["heapUsedBytes"] / mib),
               ("Non-heap", "MiB", lambda x: x["retained"]["nonHeapUsedBytes"] / mib),
               ("Gradle collections", "count", lambda x: x["after"]["gcCount"] - x["before"]["gcCount"]),
               ("Gradle GC time", "ms", lambda x: x["after"]["gcTimeMs"] - x["before"]["gcTimeMs"])]
    if daemon:
        metrics.append(("Kotlin daemon peak RSS", "MiB", lambda x: x["compiler"]["peakRssBytes"] / mib))
    timing = []
    if "rssProtocol" in info:
        metrics += [("Gradle peak age", "ms", lambda x: x["peakAgeNs"] / 1e6),
                    ("Gradle maximum sample gap", "ms", lambda x: x["maxGapNs"] / 1e6)]
        if daemon:
            metrics += [("Kotlin daemon peak age", "ms", lambda x: x["compiler"]["peakAgeNs"] / 1e6),
                        ("Kotlin daemon maximum sample gap", "ms", lambda x: x["compiler"]["maxGapNs"] / 1e6)]
        timing = ["Peak age measures time from the last observed maximum to the final sample of each JVM. "
                  f"Polls pause for {SAMPLE_PAUSE_MS} ms. Intervals above {compiler_rss.MAX_GAP_MS[info['system']]} ms "
                  "invalidate the measurement. Shorter spikes can still go unobserved."]
    lines = [f"# {title}", "",
             f"Kotlin {info['kotlin']} · {info['classes']} classes · paired rounds with fresh daemons {len(rounds)}",
             f"`{rounds[0]['before']['revision']}` → `{info['revision']}`",
             "", "Peak RSS is the largest sample between task entry and exit. It excludes the forced GC. "
             "Live heap and non-heap cover the Gradle JVM after that GC. Clean and incremental tasks share "
             "the same processes within a round. Memory is in MiB. Gradle GC counters exclude the forced collection. "
             "Intervals resample complete pairs. Use separate builds to measure time.",
             "Kotlin sampling starts when its GC log appears. Peaks can occur at different times." if daemon else "",
             *timing, "", "| Model | Task | Metric | Before | After | Δ 95% |",
             "| --- | --- | --- | ---: | ---: | --- |"]
    for label in ENGINES:
        for phase in ("clean", "incremental"):
            for name, unit, value in metrics:
                a, b, ci = comparison(*([value(r[side]["results"][label][phase]) for r in rounds]
                                        for side in ("before", "after")))
                if observations is not None:
                    observations.append(dict(model=label, task=phase, metric=name, unit=unit,
                                             before=a, after=b, change95=ci))
                delta = "–" if ci is None else f"{ci[0]:+.2f} … {ci[1]:+.2f}"
                if unit == "ms":
                    name += ", ms"
                lines.append(f"| {label} | {phase} | {name} | {a:.2f} | {b:.2f} | {delta} |")
    return "\n".join(lines) + "\n"


def description(info, args):
    if not platform.node():
        raise ValueError("Missing build host identity")
    return dict(info, classes=args.classes, kotlin=args.kotlin, heapMiB=args.heap_mib, system=platform.system(),
                node=hashlib.sha256(platform.node().encode()).hexdigest(),
                architecture=platform.machine(), sources={}, results={}, samplePauseMs=SAMPLE_PAUSE_MS,
                rssProtocol=compiler_rss.PROTOCOL, rssSource=compiler_rss.SOURCE[platform.system()],
                scope=("Separate Gradle and K2 daemon RSS, retained Gradle bytes" if args.daemon else
                       "Gradle and in-process K2, sampled task RSS before explicit GC, whole-JVM retained bytes"))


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
    parser.add_argument("--profile", choices=PROFILES)
    parser.add_argument("--classes", type=int)
    parser.add_argument("--kotlin", default=compiler((ROOT / "integration/settings.gradle.kts").read_bytes()))
    parser.add_argument("--heap-mib", type=int, default=2048)
    parser.add_argument("--isolate-compiler", dest="daemon", action="store_true",
                        help="Measure the Gradle and Kotlin daemon processes separately")
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--rounds", type=int)
    parser.add_argument("--output", type=Path, default=ROOT / "build/compiler-memory")
    args = parser.parse_args()
    if args.profile:
        if args.classes is not None or args.rounds is not None:
            parser.error("Use --profile or explicit --classes and --rounds")
        args.classes, args.rounds = PROFILES[args.profile]
    else:
        args.classes = 3 if args.classes is None else args.classes
        args.rounds = 1 if args.rounds is None else args.rounds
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
