"""Run isolated cache, concurrency and class-loader lifetime checks on JDK 17."""
import argparse
import json
import os
from pathlib import Path
import re
import signal
from statistics import median
import subprocess
import tempfile
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
CORE = ROOT / "integration/concurrency"
HOST = ROOT / "integration/retention"
PUBLICATION = {
    "AccessVisibility": {"0, 42", "42, 42"},
    "CachePublication": {"-1, 42", "42, 42"},
    "MemberPublication": {"42, 42, 1"},
    "InheritedPublication": {"42, 42, 1"},
    "RetainedPublication": {"42, 42, 1"},
}
REWRITES = {
    "RetentionKt": ("indexedCallable",),
    "LoadersKt": ("indexedCallable", "liteClass", "litePackage", "setIndexedAccessible", "setLiteAccessible"),
    "SuspendRacesKt": ("indexedCallSuspend", "indexedCallSuspendBy"),
    "RacesKt": ("setIndexedAccessible", "setLiteAccessible"),
}
HOST_VM = ["-Xmx64m", "-XX:MaxMetaspaceSize=96m", "-XX:+ClassUnloading", "-XX:-DisableExplicitGC", "-Xverify:all"]
DIAGNOSTICS = [
    "-XX:StartFlightRecording=filename=retention.jfr,settings=profile,dumponexit=true,maxsize=16m",
    "-Xlog:gc+heap=debug,gc+metaspace=info:file=retention-gc.log:uptime,level,tags:filecount=1,filesize=4m",
    "-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath=oom.hprof", "-Dreflekt.dumpHeap=true",
]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_lincheck(output):
    blocks = re.split(r"^lincheck (\w+) passed$", output, flags=re.M)
    stages = blocks[1::2]
    require(stages == ["model", "stress"], "Incomplete Lincheck strategies")
    scenarios = r"^= Scenario (\d+) / (\d+) =$"
    expected = [(str(i), "23") for i in range(1, 24)]
    for stage, block in zip(stages, blocks[::2]):
        require(re.findall(scenarios, block, re.M) == expected, f"Incomplete Lincheck {stage} scenarios")
    require(not re.search(scenarios, blocks[-1], re.M), "Unexpected trailing Lincheck scenarios")
    return {"strategies": stages, "scenarios": len(expected) * len(stages)}


def check_jcstress(output):
    runs = re.findall(r"^\(Results: (.*)\)$", output, re.M)
    final = re.fullmatch(r"(\d+) planned; (\d+) passed, 0 failed, 0 soft errs, 0 hard errs", runs[-1] if runs else "")
    require(final and final[1] == final[2] and int(final[1]) >= len(PUBLICATION),
            "Incomplete JCStress forks")
    summary = output.partition("RUN RESULTS:")[2]
    blocks = re.split(r"^\.+ \[OK\] stress\.(\w+)\s*$", summary, flags=re.M)
    require(sorted(blocks[1::2]) == sorted(PUBLICATION), "Unexpected JCStress results")
    totals = {}
    for name, block in zip(blocks[1::2], blocks[2::2]):
        rows = re.findall(r"^\s*(-?\d+(?:, -?\d+)+)\s+([\d,]+)\s+\S+%\s+(\w+)", block, re.M)
        require(len(rows) == len(re.findall(r"^\s*-?\d+,", block, re.M)), f"Invalid JCStress row in {name}")
        require(all(outcome in PUBLICATION[name] and status == "Acceptable" for outcome, _, status in rows),
                f"Forbidden observation in {name}")
        counts = dict.fromkeys(sorted(PUBLICATION[name]), 0)
        require(len({row[0] for row in rows}) == len(rows), f"Duplicate observation in {name}")
        for outcome, samples, _ in rows:
            require(re.fullmatch(r"\d+|\d{1,3}(?:,\d{3})+", samples), f"Invalid observation count in {name}")
            counts[outcome] = int(samples.replace(",", ""))
        require(sum(counts.values()) > 0, f"No observations in {name}")
        totals[name] = counts
    return totals


def check_ordered(output):
    expected = [f"ordered {name} {outcome}" for name, states in PUBLICATION.items() if len(states) > 1
                for outcome in states]
    seen = [line for line in output.splitlines() if line.startswith("ordered ")]
    require(sorted(seen) == sorted(expected), f"Unexpected ordered publication outcomes: {seen}")
    return len(seen)


def retention_events(output):
    return [line for line in output.splitlines()
            if line.startswith(("window ", "control ", "retention ", "Exception in thread "))]


def check_control(kind, output):
    count = {"receiver": 4096, "loader": 8, "lite": 8}[kind]
    proof = f"control {kind} retainedIndex=0 reclaimed={count}"
    expected = f"java.lang.IllegalStateException: retention {kind} live=1 enqueued={count - 1} expected={count}"
    frames = re.findall(r"^\s+at stress\.([\w.]+)\(", output, re.M)
    require(retention_events(output) == [proof, f'Exception in thread "main" {expected}']
            and frames == ["Pending.await", "RetentionKt.control", "RetentionKt.main"],
            f"The {kind} retention control failed for another reason")


def check_heap(output):
    events = retention_events(output)
    rows = re.findall(r"^window (\d+) receivers=(\d+) loaders=(\d+) owners=(\d+) unloaded=(\d+) heap=(\d+)$",
                      output, re.M)
    windows = [tuple(map(int, row)) for row in rows]
    expected = [(i, i * 50_000, i * 50, i * 50) for i in range(1, 21)]
    require([row[:4] for row in windows] == expected and len(events) == len(windows) + 1
            and events[-1] == "retention passed", "Incomplete retention workload")
    _, receivers, loaders, owners, _, _ = windows[-1]
    unloaded = [row[4] for row in windows]
    require(unloaded == sorted(unloaded) and unloaded[-1] >= owners, "Missing class unloading evidence")
    used = [row[5] for row in windows]
    require(all(0 < sample <= 64 * 1024**2 for sample in used), "Invalid retained heap")
    first, last = median(used[5:10]), median(used[-5:])
    require(last - first <= 512 * 1024, f"Retained heap grew from {first} to {last} bytes")
    # A slow ramp can fit under the median bound without ever reaching a plateau.
    require(not all(b > a for a, b in zip(used[5:], used[6:])),
            "Retained heap grew at every observation after warmup")
    return {"receivers": receivers, "loaders": loaders, "owners": owners, "unloaded_classes": unloaded,
            "heap_bytes": used, "median_growth_bytes": last - first}


def check_classpath(cp, payload):
    forbidden = {"kotlin/reflect/full/KClasses.class", "META-INF/services/io.heapy.reflekt.platform.PlatformFallback",
                 "payload/Owner.class"}
    for entry in cp.split(os.pathsep):
        path = Path(entry)
        if path.is_file():
            with ZipFile(path) as jar:
                require(forbidden.isdisjoint(jar.namelist()), f"Full, fallback or child type in {path.name}")
        else:
            require(not any((path / item).exists() for item in forbidden), f"Invalid host directory {path}")
    with ZipFile(payload) as jar:
        require({"payload/Owner.class", "META-INF/services/io.heapy.reflekt.index.ReflektIndex"} <= set(jar.namelist()),
                "Missing generated payload service")


def check_bytecode(code):
    blocks = dict(re.findall(r"^public final class stress\.(\w+) \{\n(.*?)^\}$", code, re.M | re.S))
    for owner, methods in REWRITES.items():
        for method in methods:
            require(re.search(rf"Method io/heapy/reflekt/\S+\.{method}:", blocks.get(owner, "")),
                    f"Missing rewrite {owner}.{method}")


def run(folder, name, args, *, timeout=300, expected=0):
    path = folder / f"{name}.log"
    print(f"Running {name}", flush=True)
    with path.open("w") as log:
        process = subprocess.Popen(args, stdout=log, stderr=subprocess.STDOUT, cwd=folder, start_new_session=True)
        try:
            code = process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            try:
                if args[0] == "java":
                    # The group also contains any JCStress forked VMs.
                    os.killpg(process.pid, signal.SIGQUIT)
                    with (folder / f"{name}.threads").open("w") as dump:
                        subprocess.run(["jcmd", str(process.pid), "Thread.print"], timeout=15,
                                       stdout=dump, stderr=subprocess.STDOUT)
            finally:
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait()
            raise RuntimeError(f"Timed out running {name}. See {path}") from None
    output = path.read_text(errors="replace")
    if code != expected:
        raise RuntimeError(f"{name} exited with {code}, expected {expected}\n{output[-2500:]}")
    return output


def core(folder, gradle):
    version = next(line.split("=", 1)[1] for line in (ROOT / "gradle.properties").read_text().splitlines()
                   if line.startswith("version="))
    jar = ROOT / f"core/build/libs/reflekt-core-{version}.jar"
    run(folder, "build-core-tests", [*gradle, "-p", CORE, f"-PcoreJar={jar}", "classpaths"], timeout=600)
    jc = ["java", "-Xmx512m", "-cp", (CORE / "build/jcstress.cp").read_text()]
    cycles = run(folder, "publication", [*jc, "stress.PublicationCyclesKt"], timeout=90)
    require("publication cycles=64 retries=64" in cycles.splitlines(), "Publication retries missing")
    lincheck = run(folder, "lincheck", [
        "java", "-Xmx512m", "-cp", (CORE / "build/lincheck.cp").read_text(), "stress.CacheOperationsKt",
    ], timeout=600)
    models = check_lincheck(lincheck)
    results = run(folder, "jcstress", [
        *jc, "org.openjdk.jcstress.Main", "-m", "quick", "-c", "2", "-af", "NONE",
        "-f", "1", "-iters", "3", "-time", "200", "-sc", "false", "-jvmArgs", "-XX:ActiveProcessorCount=2",
        "-v", "-t", r"^stress\.", "-r", "jcstress",
    ])
    samples = check_jcstress(results)
    return {"lincheck": models, "jcstress_samples": {k: sum(row.values()) for k, row in samples.items()},
            "jcstress_outcomes": samples, "ordered_outcomes": check_ordered(cycles),
            "publication_cycles": 64, "retries": 64}


def consumer(folder, gradle, compiler):
    run(folder, "build-consumer", [*gradle, "-p", HOST, f"-Pcompiler={compiler}", "classpaths"], timeout=600)
    cp = (HOST / "build/host.cp").read_text()
    payload = (HOST / "build/payload.cp").read_text()
    check_classpath(cp, payload)
    code = run(folder, "bytecode", ["javap", "-c", "-p", "-classpath", cp, *(f"stress.{k}" for k in REWRITES)])
    check_bytecode(code)
    host = ["java", *HOST_VM, "-cp", cp]
    races = run(folder, "races", [*host, "stress.RacesKt", payload])
    for outcome in ("loader races=32 reclaimed=64", "access kotlin=256 lite=256",
                    "shared access kotlin=128 lite=128", "suspensions positional=258 named=258"):
        require(outcome in races.splitlines(), f"Missing {outcome}")
    memory = ["-cp", cp, "stress.RetentionKt", payload]
    return {"compiler": compiler, "retention": retention(folder, memory), "races": 32, "suspensions": 516}


def retention(folder, memory):
    # Finish JIT work synchronously so background compilation doesn't drift
    # across post-GC samples. Leave the separate race workload asynchronous.
    host = ["java", *HOST_VM, "-Xbatch"]
    for kind in ("loader", "receiver", "lite"):
        output = run(folder, "retain-" + kind, [*host, *memory, kind], expected=1)
        check_control(kind, output)
    try:
        return check_heap(run(folder, "retention", [*host, *memory]))
    except (RuntimeError, ValueError):
        # Keep raw recordings and heap dumps local. CI collects GC and JFR summaries with the logs.
        for name, command in (
            ("diagnostics", [*host, *DIAGNOSTICS, *memory]),
            ("jfr-summary", ["jfr", "summary", "retention.jfr"]),
        ):
            try:
                run(folder, name, command)
            except (OSError, RuntimeError) as replay:
                print(replay)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=["all", "core", "consumer"], default="all")
    parser.add_argument("--compiler", choices=["2.4.21", "2.5.0"], default="2.5.0")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    reports = ROOT / "build/reports/runtime-stress"
    reports.mkdir(parents=True, exist_ok=True)
    folder = Path(tempfile.mkdtemp(prefix=f"{args.suite}-{args.compiler}-", dir=reports))
    print(f"Logs and results in {folder}", flush=True)
    gradle = [ROOT / "gradlew", "--max-workers=2", "--no-build-cache", "--console=plain"]
    if args.offline:
        gradle.append("--offline")
    build = [*gradle, "-p", ROOT, ":reflekt-core:jar"]
    if args.suite != "core":
        build.append("publishAllPublicationsToFixtureRepository")
    run(folder, "publish-local", build, timeout=900)
    results = {}
    if args.suite != "consumer":
        results["core"] = core(folder, gradle)
    if args.suite != "core":
        results["consumer"] = consumer(folder, gradle, args.compiler)
    (folder / "summary.json").write_text(json.dumps(results, indent=2) + "\n")
    print(json.dumps(results))


if __name__ == "__main__":
    main()
