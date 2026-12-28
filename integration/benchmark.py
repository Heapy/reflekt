"""Measure Kotlin API usage and pre-resolved constructor handles in forked JVMs."""
import argparse
import json
from math import sqrt
import os
import platform
import random
import re
import statistics
import subprocess
import time
from zipfile import ZipFile

from benchmark_forks import CLASSES, JAVA, OPERATIONS, elapsed, merge_forks, reported_metrics
from benchmark_inputs import ROOT, consumer, fingerprint, inputs, resolved_jars, verified_sizes, verify_inputs
from benchmark_workload import compiler

REPORT = ROOT / "build/benchmark/results"
API = ["full", "lite", "reflekt", "reflektLite", "reflektFull"]
HANDLES = ["direct", "java", "kotlin", "lite", "indexedLite", "typed", "adapter"]
LEGACY_SERVICE = "META-INF/services/io.heapy.reflekt.ReflektIndex"
SERVICE = "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
PROFILES = {
    # forks, warmups, measurements per fork, iteration time, new JVMs per cold case
    "smoke": (1, 1, 1, "100ms", 1),
    "quick": (2, 3, 5, "300ms", 7),
    "standard": (3, 4, 6, "1s", 21),
}


def prepare_classpath(command, waits=(30, 90)):
    # Only the untimed API build is eligible. A failed trial must invalidate its run.
    for delay in (*waits, None):
        result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        print(result.stdout, end="", flush=True)
        if result.returncode == 0:
            return
        if delay is None or "Received status code 429 from server:" not in result.stdout:
            result.check_returncode()
        print(f"Repository throttled this classpath build. Retrying in {delay}s.", flush=True)
        time.sleep(delay)


def gradle(project, module, *tasks, engine=None, dispatch=False, matrix=None, prepare=False):
    version = compiler((project / "settings.gradle.kts").read_bytes())
    command = [ROOT / "gradlew", "-p", project, "--console=plain", "-Pkotlin.incremental=true", f"-Pcompiler={version}"]
    if engine:
        command.append(f"-Pengine={engine}")
    if dispatch:
        command.append("-Pdispatch=true")
    if matrix:
        command.append(f"-Pmatrix={matrix}")
    command.extend(f":{module}:{task}" for task in tasks)
    if prepare:
        return prepare_classpath(command)
    start = time.perf_counter()
    subprocess.run(command, check=True)
    return time.perf_counter() - start


def prepare_handles(project, published):
    module = project / "benchmarks"
    gradle(project, "benchmarks", "help")
    clean = gradle(project, "benchmarks", "clean", "jar", "benchmarkClasspath")
    target = module / "src/main/kotlin/perf/Target.kt"
    original = target.read_text()
    edited = original.replace("number: Int)", "number: Int) { val next get() = number + 1 }")
    if original == edited:
        raise RuntimeError("Incremental edit no longer matches Target.kt")
    try:
        target.write_text(edited)
        incremental = gradle(project, "benchmarks", "jar", "benchmarkClasspath")
    finally:
        target.write_text(original)
    # Benchmark exactly the sources checked in, not the incremental mutation.
    gradle(project, "benchmarks", "jar", "benchmarkClasspath")
    jar = module / "build/libs/benchmarks.jar"
    print(f"Gradle wall clock: clean {clean:.2f}s, incremental {incremental:.2f}s, JAR {jar.stat().st_size} B")
    cp = (module / "build/classpath.txt").read_text()
    jars = resolved_jars(cp, application=None)
    verified_sizes(jars, published)
    return cp, {
        "runtimeJars": jars,
        "cleanSeconds": clean, "incrementalSeconds": incremental, "jarBytes": jar.stat().st_size,
    }


def index_entries(archive):
    return [entry for entry in archive.infolist() if entry.filename.startswith(
        ("perf/ReflektIndex_", "io/heapy/reflekt/generated/", SERVICE, LEGACY_SERVICE))]


def endpoints(project, count=32, annotated=False, pair=False):
    folder = project / "api-benchmarks/src/dispatch/kotlin/perf"
    values = []
    for i in range(count):
        (folder / f"Handler{i}.kt").write_text(
            "package perf\n\n" + ("@Service " if annotated else "") +
            f"class Handler{i}(val number: Int) : Endpoint {{\n"
            "    fun plus(delta: Int = 7) = number + delta\n" +
            ("    fun combine(a: Int, b: Int) = number + a - b\n" if pair else "") +
            "    override fun handle(input: Int) = plus(input)\n}\n"
        )
        values.append(f"Handler{i}({1000 + i})")
    (folder / "Handlers.kt").write_text(
        "package perf\n\ninternal fun endpoints() = arrayOf<Endpoint>(" + ", ".join(values) + ")\n"
    )


def check_dependencies(engine, jars, *, matrix=None, allow_legacy=False):
    legacy = allow_legacy and any(name.startswith("runtime-") for name in jars)
    for prefix, expected in {
        "kotlin-reflect-": engine in ("full", "reflektFull"),
        "kotlinx.reflect.lite-": engine in ("lite", "reflektLite"),
        "runtime-": legacy and engine.startswith("reflekt"),
        "reflekt-runtime-": not legacy and engine.startswith("reflekt"),
        "reflekt-core-": not legacy and engine.startswith("reflekt"),
        "reflekt-lite-": not legacy and engine == "reflektLite",
        "reflekt-fallback-": not legacy and engine == "reflektFull",
        "reflekt-dsl-": matrix == "discovery",
    }.items():
        if sum(name.startswith(prefix) for name in jars) != int(expected):
            raise RuntimeError(f"Unexpected {prefix} dependency in {engine}: {list(jars)}")


def prepare_api(project, engine, dispatch=False, matrix=None, output=REPORT, *, published, allow_legacy=False):
    gradle(project, "api-benchmarks", "clean", "benchmarkClasspath",
           engine=engine, dispatch=dispatch, matrix=matrix, prepare=True)
    folder = project / "api-benchmarks/build" / engine
    classpath = (folder / "classpath.txt").read_text()
    entries = resolved_jars(classpath)
    jars = verified_sizes(entries, published)
    check_dependencies(engine, jars, matrix=matrix, allow_legacy=allow_legacy)
    with ZipFile(classpath.partition(os.pathsep)[0]) as jar:
        index = index_entries(jar)
    if bool(index) != engine.startswith("reflekt"):
        raise RuntimeError(f"Unexpected index in {engine}")
    workload = ["perf.Route"] if dispatch else ["perf.Workload", "perf.WorkloadKt"]
    if matrix == "calls":
        workload += ["perf.Arity", "perf.Features", "perf.CallerKt"]
        if engine in ("full", "reflekt"):
            workload.append("perf.AnnotationLookup")
    if matrix == "discovery":
        workload.append("perf.DiscoveryKt")
    if matrix == "passes":
        workload.append("perf.LiteralsKt")
    if matrix == "receivers":
        workload.append("perf.PairRoute")
    bytecode = subprocess.check_output(
        ["javap", "-c", "-p", "-classpath", classpath, "perf.ApiKt", *workload],
        text=True,
    )
    (output / f"{engine}.bytecode.txt").write_text(bytecode)
    check_call_sites(engine, dispatch, matrix, bytecode)
    if matrix == "receivers" and engine == "reflekt":
        subprocess.run([*JAVA, "-cp", classpath, "perf.PairRouteKt"], check=True)
    subprocess.run([*JAVA, "-cp", classpath, "perf.ApiCalls", engine], check=True)
    return classpath, {"jars": jars, "classpath": entries,
                       "indexCompressedBytes": sum(item.compress_size for item in index)}


def check_call_sites(engine, dispatch, matrix, bytecode):
    if engine in ("full", "lite"):
        valid = "io/heapy/reflekt/" not in bytecode
    elif matrix == "passes":
        # benchmark_passes checks the exact combination for each disabled transformation.
        valid = engine == "reflekt" and "indexedCallable:" in bytecode and "indexedClassFlag:" in bytecode
    elif engine == "reflektLite":
        valid = "LiteKt.liteClass:" in bytecode and "liteSingleMember:" in bytecode and "getLiteKClass:" not in bytecode
    else:
        expected = ["indexedCallable:", "indexedSingleMember:", "indexedMemberTarget:"]
        if not dispatch:
            expected += ["indexedClassFlag:", "indexedSingleConstructor:", "indexedConstructorTarget:"]
        valid = all(name in bytecode for name in expected)
    if matrix == "calls":
        suspended = {"reflekt": "indexedCallSuspend:", "reflektLite": "liteCallSuspend:"}
        valid &= suspended.get(engine, "KCallables.callSuspend:") in bytecode
        valid &= "KCallable.getReturnType:" in bytecode
        if engine == "reflekt":
            valid &= "indexedAnnotations:" in bytecode
    if matrix == "receivers" and engine == "reflekt":
        pair = bytecode.partition("class perf.PairRoute")[2]
        valid &= "indexedCallable:" in pair and "indexedSingleMember:" in pair
    if not valid:
        raise RuntimeError(f"Unexpected Kotlin call sites for {engine}")


def first_use_sample(start, end, output):
    sample = {"wallMs": (end - start) / 1e6, "firstUseMs": int(output.strip()) / 1e6}
    elapsed(sample)
    return sample


def first_use(cp, *main, observations=None):
    start = time.perf_counter_ns()
    result = subprocess.check_output([*JAVA, "-cp", cp, *main], text=True)
    end = time.perf_counter_ns()
    if observations is not None:
        observations.append(dict(startNs=start, endNs=end, stdout=result, main=main))
    return first_use_sample(start, end, result)


def cold_order(cases, repeats):
    order = list(cases)
    shuffle = random.Random(42)
    for _ in range(repeats):
        shuffle.shuffle(order)
        yield from order


def cold(cases, repeats, *, observations=None):
    times = {key: [] for key in cases}
    for key in cold_order(cases, repeats):
        times[key].append(first_use(*cases[key], observations=observations))
        if observations is not None:
            observations[-1]["case"] = key
    for key, samples in times.items():
        first = statistics.median(s["firstUseMs"] for s in samples)
        wall = statistics.median(s["wallMs"] for s in samples)
        print(f"{key} first use {first:.2f} ms, process {wall:.2f} ms (median of {repeats})")
    return times


def run_jmh(classpath, benchmark, target, settings, *, threads=1, count=None, env=None, artifact=None):
    forks, warmup, iterations, duration, _ = settings
    pattern = f"^{re.escape(benchmark)}$" if benchmark.count(".") == 2 else benchmark
    subprocess.run([*JAVA, "-cp", classpath, "org.openjdk.jmh.Main", pattern, "-foe", "true",
                    "-wi", str(warmup), "-i", str(iterations), "-f", str(forks), "-t", str(threads),
                    *(["-p", f"count={count}"] if count is not None else []),
                    *(["-p", f"artifact={artifact}"] if artifact is not None else []),
                    "-w", duration, "-r", duration, "-prof", "gc", "-rf", "json", "-rff", target], check=True, env=env)
    return json.loads(target.read_text())


def fork_order(suite, profile):
    """Shuffle whole methods each round. Keep all engines for the same method adjacent."""
    workloads = ("api", "handles") if suite == "all" else (suite,)
    groups = [(kind, name) for kind in workloads for name in sorted(OPERATIONS[kind])]
    rng = random.Random(42)
    plan = []
    for _ in range(PROFILES[profile][0]):
        rng.shuffle(groups)
        current = []
        for kind, name in groups:
            choices = ["handles"] if kind == "handles" else rng.sample(API, len(API))
            current.extend([engine, f"{CLASSES[kind]}.{name}"] for engine in choices)
        plan.append(current)
    return plan


def workload_for(engine, suite):
    return "handles" if engine == "handles" else "dispatch" if suite == "dispatch" else "api"


def fork_ci(samples):
    # Independent observations are JVMs, not iterations sharing one JIT profile.
    n = len(samples)
    if n == 1:
        return None
    critical = {2: 12.706204736432095, 3: 4.302652729911275}
    return critical[n] * statistics.stdev(map(statistics.mean, samples)) / sqrt(n)


def interleaved(classpaths, suite, profile):
    plan = fork_order(suite, profile)
    settings = (1, *PROFILES[profile][1:])
    for i, current in enumerate(plan):
        destination = REPORT / "forks" / str(i)
        destination.mkdir(parents=True, exist_ok=True)
        for engine, method in current:
            name = method.split(".")[-1]
            target = destination / f"{engine}-{name}.json"
            entry, = run_jmh(classpaths[engine], method, target, settings)
            reported_metrics(entry, method, settings)
    results = {}
    for engine in classpaths:
        combined, results[engine] = combined_results(REPORT, engine, suite, profile)
        (REPORT / f"jmh-{engine}.json").write_text(json.dumps(combined, allow_nan=False))
    return plan, results


def combined_results(folder, engine, suite, profile):
    kind = workload_for(engine, suite)
    combined = {name: merge_forks(folder, engine, name, f"{CLASSES[kind]}.{name}", PROFILES[profile])
                for name in sorted(OPERATIONS[kind])}
    rows = {name: dict(ns=data["primaryMetric"]["score"], error=None,
                       forkCI95=fork_ci(data["primaryMetric"]["rawData"]),
                       bytes=data["secondaryMetrics"]["gc.alloc.rate.norm"]["score"])
            for name, data in combined.items()}
    return list(combined.values()), rows


def render_summary(report):
    lines = ["# Reflekt JVM benchmarks", "",
             f"Commit `{report['revision']}`, {report['profile']} run, {report['platform']}",
             "", report["java"].splitlines()[0], ""]
    if report["dirty"]:
        lines += ["Local changes were present. This run cannot be published.", ""]
    if report["profile"] == "smoke":
        lines += ["Smoke check only. Do not compare timings.", ""]
    for engine, results in report["warm"].items():
        lines += [f"### {engine}", "", "| Operation | ns/op | 95% fork CI | B/op |",
                  "| --- | ---: | ---: | ---: |"]
        for name, result in results.items():
            error = f"±{result['forkCI95']:.2f}" if result['forkCI95'] is not None else "n/a"
            lines.append(f"| {name} | {result['ns']:.2f} | {error} | {result['bytes']:.1f} |")
        lines.append("")
    lines += ["### Fresh JVM medians", "", "| Case | First use, ms | Process, ms |",
              "| --- | ---: | ---: |"]
    for engine, samples in report["cold"].items():
        first = statistics.median(s["firstUseMs"] for s in samples)
        wall = statistics.median(s["wallMs"] for s in samples)
        lines.append(f"| {engine} | {first:.2f} | {wall:.2f} |")
    return "\n".join(lines) + "\n"


def comparison_inputs(folder, report, classpaths):
    cpu = folder / "cpu.txt"
    return dict(revision=report["revision"], suite=report["suite"], java=report["java"], platform=report["platform"],
                jvmArgs=JAVA[1:], classpaths=classpaths, cpu=fingerprint(cpu) if cpu.exists() else None,
                bytecode={engine: fingerprint(folder / f"{engine}.bytecode.txt") for engine in classpaths},
                forks=[[fingerprint(folder / "forks" / str(i) / f"{engine}-{method.split('.')[-1]}.json")
                        for engine, method in group] for i, group in enumerate(report["forkOrder"])])


def cold_mains(suite):
    mains = {}
    if suite in ("handles", "all"):
        mains.update({f"handles.{case}": ("perf.Cold", case) for case in HANDLES})
    if suite != "handles":
        mains.update({engine: ("perf.DispatchCalls" if suite == "dispatch" else "perf.FirstUse",) for engine in API})
    return mains


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=["all", "handles", "api", "dispatch"], default="all",
                        help="all covers API and handle baselines. dispatch measures 32 rotating receivers separately")
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    parser.add_argument("--smoke", action="store_const", const="smoke", dest="profile")
    args = parser.parse_args()
    with consumer("jmh-") as project:
        measure(project, args)


def measure(project, args):
    REPORT.mkdir(parents=True, exist_ok=True)
    report = {
        **inputs(),
        "java": subprocess.check_output(["java", "-version"], stderr=subprocess.STDOUT, text=True).strip(),
        "platform": f"{platform.system()} {platform.machine()}",
        "suite": args.suite, "profile": args.profile, "settings": PROFILES[args.profile], "artifacts": {}, "warm": {},
    }
    record = args.suite in ("all", "dispatch") and args.profile == "standard"
    classpaths = {}
    if args.suite in ("handles", "all"):
        classpaths["handles"], report["build"] = prepare_handles(project, report["published"])
        if record:
            code = subprocess.check_output(["javap", "-c", "-p", "-classpath", classpaths["handles"],
                                            "perf.Construct", "perf.Cold"], text=True)
            (REPORT / "handles.bytecode.txt").write_text(code)
    dispatch = args.suite == "dispatch"
    if dispatch:
        endpoints(project)
    if args.suite in ("api", "all", "dispatch"):
        for engine in API:
            classpaths[engine], report["artifacts"][engine] = prepare_api(
                project, engine, dispatch, published=report["published"])
    verify_inputs(report)
    cases = {key: (classpaths[key.split(".")[0]], *main) for key, main in cold_mains(args.suite).items()}
    observations = [] if record else None
    report["cold"] = cold(cases, PROFILES[args.profile][-1], observations=observations)
    (REPORT / "measurements.json").write_text(json.dumps(report, indent=2))
    report["forkOrder"], report["warm"] = interleaved(classpaths, args.suite, args.profile)
    verify_inputs(report)
    if record:
        jars = {engine: resolved_jars(cp, application=None) for engine, cp in classpaths.items()}
        raw = dict(cold=observations, inputs=comparison_inputs(REPORT, report, jars))
        target = REPORT / "observations.json"
        target.write_text(json.dumps(raw, allow_nan=False))
        report["observations"] = fingerprint(target)
    (REPORT / "summary.md").write_text(render_summary(report))
    (REPORT / "measurements.json").write_text(json.dumps(report, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
