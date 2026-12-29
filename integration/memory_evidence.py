"""Replay paired Gradle and Kotlin compiler memory measurements without launching either JVM."""
import argparse
from pathlib import Path
import re

import compiler_rss
from benchmark import check_dependencies
from benchmark_inputs import ROOT, check_input, raw_json, same, verified_sizes
from benchmark_scale import model_source, provider_count
from benchmark_workload import dependencies, identity, require_same
from compiler_daemon import daemon_identity, daemon_peak, daemon_pid
from compiler_memory import (ENGINES, PROFILES, SAMPLE_PAUSE_MS, check_daemons, memory, report, same_settings,
                             schedule, task_digest)
from scale_compilation import compilation


def compile_identity(folder, text, engine, info):
    clean = folder.name == "clean"
    daemon = "compilerJvm" in info
    tasks = ":scale:clean, :scale:scaleClasspath" if clean else ":scale:scaleClasspath"
    current, = re.findall(r"^  current dir = (.+)$", text, re.M)
    options, = re.findall(r"^  system properties args = \[(.+)\]$", text, re.M)
    properties, = re.findall(r"^  project properties args = \[(.+)\]$", text, re.M)
    dest, = re.findall(r'"-Xlog:gc=info:file=(.+?)/gc-%p.log"', options)
    role = folder.parent.parts[-3:]
    strategy = "daemon" if daemon else "in-process"
    required = [f"kotlin.compiler.execution.strategy: {strategy}", "kotlin.incremental: true",
                "kotlin.daemon.useFallbackStrategy: false", f"compiler: {info['kotlin']}", f"scaleEngine: {engine}"]
    if (re.findall(r"^  tasks = \[(.+)\]$", text, re.M) != [tasks] or Path(dest).parts[-3:] != role
            or not Path(dest).is_absolute() or not Path(current).is_absolute()
            or re.findall(r"-Xmx(\d+)m\b", options) != [str(info["heapMiB"])]
            or "-XX:-DisableExplicitGC -XX:-ExplicitGCInvokesConcurrent" not in options
            or any(properties.split(", ").count(key) != 1 for key in required)):
        raise ValueError(f"Wrong task, engine, JVM options or output folder in {folder}")
    return Path(current), Path(dest)


def read_task(folder, row, info, engine, inventory, *, legacy=False):
    probe = folder / "probe"
    events = [raw_json(probe / f"{step}.json") for step in ("before", "after", "retained")]
    if any((probe / f"{step}.ack").read_bytes() for step in ("before", "after")):
        raise ValueError(f"Invalid acknowledgement in {probe}")
    start, end = row["gcRange"]
    pid = events[0]["pid"]
    log, = folder.parent.glob("gc-*.log*")
    if (log.name != f"gc-{pid}.log" or type(start) is not int or type(end) is not int
            or not 0 <= start < end <= log.stat().st_size):
        raise ValueError(f"Unattributed GC log for {folder}")
    gc = log.read_bytes()[start:end]
    same(task_digest(folder, gc), row["rawSha256"], folder)
    historical = legacy and "rssProtocol" not in info
    if not historical:
        same(info.get("rssProtocol"), compiler_rss.PROTOCOL, "RSS sampling protocol")
        same(info.get("rssSource"), compiler_rss.SOURCE[info["system"]], "RSS source")
    elif {"maxGapNs", "peakAgeNs", "firstSampleNs", "lastSampleNs"} & row.keys():
        raise ValueError("Unexpected RSS timestamps on a legacy run")
    samples = raw_json(folder / "rss-bytes.json")
    measured = memory(*events, samples, gc.decode(), system=info["system"], legacy=historical)
    same(events[0]["jvm"], info["jvm"], "Gradle JVM")
    gradle = (folder / "gradle.log").read_text()
    if (len(re.findall("^BUILD SUCCESSFUL in ", gradle, re.M)) != 1
            or re.findall(r"^> Task :scale:compileKotlin\b(.*)$", gradle, re.M) != [""]):
        raise ValueError(f"Missing completed build or compilation in {folder}")
    clean = folder.name == "clean"
    text = (folder / "kotlin.txt").read_text()
    project, destination = compile_identity(folder, text, engine, info)
    daemon = "compilerJvm" in info
    measured.update(compilation(text, info["kotlin"], inventory, clean, engine=engine,
                                daemon_project=project if daemon else None))
    compiler = daemon_pid(folder.parent, pid)
    if daemon:
        peak = daemon_peak(folder.parent, pid, compiler, raw_json(folder / "compiler-rss-bytes.json"),
                           system=info["system"], gradle=samples, clean=clean, legacy=historical)
        marker, settings = daemon_identity(text, folder.parent, compiler, info["heapMiB"], clean,
                                           original=destination, markers=probe)
        same(settings, info["compilerJvm"], "compiler JVM")
        if settings["Version"].split()[0] != info["jvm"]["java"]:
            raise ValueError("Compiler and Gradle JDK differ")
        measured["compiler"] = dict(peak, runFile=marker)
    elif compiler or "compiler" in row or (folder / "compiler-rss-bytes.json").exists():
        raise ValueError(f"Unexpected separate compiler in {folder}")
    same(measured, {k: row.get(k) for k in measured}, folder)
    return project, destination


PHASES = ("clean", "incremental")


def expected_sources(kotlin, count):
    scale = ROOT / "integration/scale/src"
    files = {f.relative_to(scale).as_posix(): f.read_bytes() for f in scale.rglob("*") if f.is_file()}
    settings = (ROOT / "integration/settings.gradle.kts").read_bytes()
    for i in range(1, count):
        files[f"main/kotlin/Extra{i}.kt"] = model_source(f"Extra{i}").encode()
    sources = {}
    for phase in PHASES:
        files["main/kotlin/Sample.kt"] = model_source("Sample", phase == "incremental").encode()
        sources[phase] = dict(identity(settings, files, "scale", "fixture"), kotlin=kotlin)
    paths = sorted("scale/src/" + name for name in files
                   if name.startswith(("main/", "full/")) and name.endswith(".kt"))
    return sources, paths


def check_application(row, engine, info):
    jars = row["runtimeJars"]
    sizes = verified_sizes(jars, info["published"])
    check_dependencies(engine, sizes, allow_legacy="runtime" in info["published"])
    for phase in PHASES:
        data = row[phase]
        app, size = data["application"], data["size"]
        expected = provider_count(engine, info["classes"])
        if (app["name"] != "scale.jar" or not re.fullmatch("[0-9a-f]{64}", app["sha256"])
                or type(app["bytes"]) is not int or app["bytes"] <= 0):
            raise ValueError(f"Invalid application for {engine} {phase}")
        same([size["dependencies"], size["providers"], size["jarBytes"]], [sizes, expected, app["bytes"]], engine)
    if row["clean"]["application"]["sha256"] == row["incremental"]["application"]["sha256"]:
        raise ValueError("The application did not change after the edit")
    return dependencies(info["sources"]["clean"], dict(row["clean"], runtimeJars=jars), info)


def check_measurements(folder, pair, trial, inventory, pids, last, *, legacy=False):
    started, previous_sample = last
    classpaths = {label: {} for label in ENGINES}
    for label, side in schedule(trial):
        info = pair[side]
        engine = ENGINES[label]
        row = info["results"][label]
        classpaths[label][side] = check_application(row, engine, info)
        case = folder / str(trial) / side / label
        sites = set()
        for phase in PHASES:
            data = row[phase]
            sites.add(read_task(case / phase, data, info, engine, inventory, legacy=legacy))
            if "rssProtocol" in info:
                if data["firstSampleNs"] <= previous_sample:
                    raise ValueError(f"Overlapping RSS sampling windows in {case}")
                previous_sample = data.get("compiler", data)["lastSampleNs"]
            event = data["before"]
            check_daemons(pids, case, (event["pid"], event["started"]))
        first, second = row["clean"], row["incremental"]
        if (len(sites) != 1 or first["before"]["started"] <= started
                or first["gcRange"][1] > second["gcRange"][0]
                or any(first["retained"][k] > second["before"][k] for k in ("gcCount", "gcTimeMs"))):
            raise ValueError(f"Mixed projects, schedule or overlapping GC ranges in {case}")
        if "compilerJvm" in info:
            for field in ("runFile", "pid"):
                same(first["compiler"][field], second["compiler"][field], "Kotlin daemon")
        started = first["before"]["started"]
    for paths in classpaths.values():
        require_same(paths)
    return started, previous_sample


def replay(folder, after, kotlin, profile, daemon, *, legacy=False, observations=None):
    count, rounds = PROFILES[profile]
    rows = raw_json(folder / "measurements.json")
    if (type(rows) is not list or len(rows) != rounds or
            {d.name for d in folder.iterdir() if d.is_dir()} != set(map(str, range(rounds)))):
        raise ValueError(f"Missing or extra {profile} rounds")
    sources, inventory = expected_sources(kotlin, count)
    pids, last = {}, (0, 0)
    inputs = {}
    for trial, pair in enumerate(rows):
        if set(pair) != {"before", "after"}:
            raise ValueError("Expected both revisions for every round")
        for side, data in pair.items():
            check_input(data, side, after)
            same(data["sources"], sources, f"{side} source digest")
            same([data["classes"], data["kotlin"], data["heapMiB"], data["samplePauseMs"]],
                 [count, kotlin, 2048, SAMPLE_PAUSE_MS], profile)
            if (set(data["results"]) != set(ENGINES) or ("compilerJvm" in data) != daemon
                    or data["jvm"]["heapMaxBytes"] != 2048 << 20 or not data["jvm"]["java"].startswith("17.")
                    or not re.fullmatch("[a-f0-9]{64}", data["node"])
                    or data["system"] not in ("Linux", "Darwin")):
                raise ValueError("Expected the pinned host, JDK and compilation strategy")
            stable = {k: v for k, v in data.items() if k != "results"}
            same(stable, inputs.setdefault(side, stable), "trial configuration")
            for label, case in data["results"].items():
                cp = case["runtimeJars"]
                same(cp, inputs.setdefault((side, label), cp), "trial classpath")
        same_settings(pair)
        same(pair["before"]["node"], pair["after"]["node"], "host")
        last = check_measurements(folder, pair, trial, inventory, pids, last, legacy=legacy)
    verified = []
    same((folder / "summary.md").read_text(), report(rows, observations=verified), "paired memory summary")
    if observations is not None:
        observations.extend(verified)
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--replay", type=Path, required=True)
    parser.add_argument("--after", required=True)
    parser.add_argument("--kotlin", required=True)
    parser.add_argument("--profile", choices=PROFILES, required=True)
    parser.add_argument("--isolate-compiler", action="store_true")
    parser.add_argument("--legacy", action="store_true", help="Allow historical RSS readings without timestamps")
    args = parser.parse_args()
    pairs = replay(args.replay, args.after, args.kotlin, args.profile, args.isolate_compiler, legacy=args.legacy)
    if "rssProtocol" not in pairs[0]["after"]:
        print("Historical replay only. RSS intervals and peak age cannot be verified.")
    else:
        print(f"Verified {len(pairs) * len(ENGINES) * 4} compilation tasks with paired JVM memory observations")
