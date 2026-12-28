"""Measure the exact packaged methods whose allocation sites were checked by ASM."""
import hashlib
import json
import os
import shutil
from statistics import mean
import subprocess
from zipfile import ZipFile

from benchmark import PROFILES, fork_ci, run_jmh
from benchmark_forks import validate_entry
from classfiles import JAVA, TOOLS, inspect


def artifact_id(jars):
    digest = hashlib.sha256()
    for jar in jars:
        digest.update(hashlib.sha256(jar.read_bytes()).digest())
    return digest.hexdigest()


def bridges(report, sites):
    result = {}
    methods = {f"{owner}.{name}{desc}": int(length) for owner, name, desc, _, length in report.entries("METHOD")}
    for site in sites:
        target, _, shape = site.partition("(")
        owner, name = target.split(".")
        fixture = owner.removeprefix("golden/").removesuffix("Kt")
        driver = f"perf/Hot{fixture}"
        arguments, result_type = shape.split(")")
        method = f"{driver}.{name}(){result_type}"
        end = "IRETURN" if result_type in ("I", "Z") else "ARETURN"
        operations = [row for row in report.rows if row[1] == method and row[0] != "ACCESS"]
        fields = [row for row in report.entries("ACCESS") if row[0] == method]
        # ALOAD_0 + GETFIELD per argument, INVOKESTATIC and a return. Reject even an
        # unreported POP or arithmetic instruction after the target call.
        if (methods.get(method) != 4 * len(fields) + 4
                or operations != [("CALL", method, "INVOKESTATIC", owner, name, "(" + shape),
                                  ("CONTROL", method, end)]
                or any(op != "GETFIELD" or receiver != driver for _, op, receiver, *_ in fields)
                or "".join(field[-1] for field in fields) != arguments):
            raise ValueError(f"{method} must delegate directly to {site} without allocating")
        benchmark = driver.replace("/", ".") + "." + name
        if benchmark in result:
            raise ValueError(f"Ambiguous JMH method {benchmark}")
        result[benchmark] = site
    return result


def verify_routes(report, cases):
    calls = report.entries("CALL")
    for benchmark, site in cases.items():
        _, driver, name = benchmark.split(".")
        generated = f"perf/jmh_generated/{driver}_{name}_jmhTest."
        state = f"perf/jmh_generated/{driver}_jmhType"
        setup = (f"perf/{driver}.setup()V", "INVOKESTATIC", "perf/Fixture", "verify", "(Ljava/lang/String;Ljava/lang/Class;)V")
        init = [(op, desc) for source, op, owner, method, desc in calls
                if source.startswith(generated + "_jmh_tryInit_") and owner == state and method == "setup"]
        measured = [(op, method, desc) for source, op, owner, method, desc in calls
                    if source.startswith(generated + name + "_avgt_jmhStub(") and owner == state]
        expected = ("INVOKEVIRTUAL", name, "()" + site.split(")")[1])
        if calls.count(setup) != 1 or init != [("INVOKEVIRTUAL", "()V")] or measured != [expected]:
            raise ValueError(f"Missing fingerprint check or measured call in {benchmark}")


def evidence(entries, cases, identity, profile):
    results = {}
    try:
        for entry in entries:
            name = entry["benchmark"]
            site = cases[name]
            if site in results or entry.get("params") != {"artifact": identity}:
                raise ValueError(f"Duplicate or mismatched JMH fixture for {name}")
            validate_entry(entry, name, PROFILES[profile])
            latency = entry["primaryMetric"]["rawData"]
            allocations = entry["secondaryMetrics"]["gc.alloc.rate.norm"]["rawData"]
            if any(type(n) not in (int, float) for data in (latency, allocations) for row in data for n in row):
                raise ValueError(f"Non-numeric JMH metric for {name}")
            results[site] = dict(benchmark=name, bytesPerOp=mean(map(mean, allocations)),
                                 bytesCI95=fork_ci(allocations), nsPerOp=mean(map(mean, latency)),
                                 nsCI95=fork_ci(latency))
    except (KeyError, TypeError) as error:
        raise ValueError(f"Missing or malformed fixture evidence: {error}") from error
    if not results or set(results) != set(cases.values()):
        raise ValueError("Incomplete JMH fixture coverage")
    return results


def compile_driver(folder, bundle, libraries, names):
    jars = folder / "classpath"
    jars.mkdir(parents=True)
    for jar in [*bundle.glob("*.jar"), *libraries.glob("*.jar")]:
        if jar.name.startswith("jmh-generator-"):
            continue
        if (jars / jar.name).exists():
            raise ValueError(f"Duplicate fixture dependency {jar.name}")
        shutil.copyfile(jar, jars / jar.name)
    source = TOOLS / "jmh"
    classes = folder / "classes"
    processor = os.pathsep.join(map(str, sorted(libraries.glob("*.jar"))))
    subprocess.run(["javac", "--release", "17", "-g:none", "-cp", jars / "*", "-processorpath", processor,
                    "-processor", "org.openjdk.jmh.generators.BenchmarkProcessor", "-d", classes, "-s", folder / "src",
                    source / "Fixture.java", *(source / f"Hot{name}.java" for name in names)], check=True)
    with ZipFile(jars / "driver.jar", "w") as archive:
        for file in sorted(classes.rglob("*")):
            if file.is_file():
                archive.write(file, file.relative_to(classes))


def check_driver(folder, mode, version, sites, profile=None, *, replay=False):
    app = folder / "classpath" / f"{mode}.jar"
    jars = [app, *sorted(set(app.parent.glob("*.jar")) - {app})]
    if [p.name for p in jars if p.name.startswith("kotlin-stdlib-")] != [f"kotlin-stdlib-{version}.jar"]:
        raise ValueError("Missing or mismatched Kotlin version on the measured classpath")
    identity = artifact_id(jars)
    cp = os.pathsep.join(map(str, jars))
    scan = inspect("consumer", folder / "classpath/driver.jar", save=None if replay else folder / "driver.tsv")
    cases = bridges(scan, sites)
    verify_routes(scan, cases)
    if not replay:
        listing = subprocess.check_output([JAVA, "-cp", cp, "org.openjdk.jmh.Main", "-l"], text=True)
        if sorted(listing.splitlines()[1:]) != sorted(cases):
            raise ValueError(f"Unexpected JMH benchmarks for {mode}: {listing}")
        for main in sorted({name.rsplit(".", 1)[0] for name in cases}):
            subprocess.run([JAVA, "-Xverify:all", "-cp", cp, main, identity], check=True)
    result = dict(artifact=identity, benchmarks=cases, profile=profile)
    if profile:
        raw = folder / "raw"
        if not replay:
            raw.mkdir()
            for name in sorted(cases):
                run_jmh(cp, name, raw / f"{name}.json", PROFILES[profile], artifact=identity)
        if set(raw.iterdir()) != {raw / f"{name}.json" for name in cases}:
            raise ValueError(f"Missing or unexpected JMH files for {mode}")
        entries = []
        for name in sorted(cases):
            entry, = json.loads((raw / f"{name}.json").read_text())
            if entry["benchmark"] != name:
                raise ValueError(f"Swapped JMH result for {name}")
            entries.append(entry)
        result["measurements"] = evidence(entries, cases, identity, profile)
        result["rawSha256"] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in raw.iterdir()}
    if artifact_id(jars) != identity:
        raise ValueError("The verified classpath changed during the fixture check")
    return result


def markdown(summaries, version, profile):
    def estimate(value, error):
        return f"{value:.5g}" if error is None else f"{value:.5g} ± {error:.3g}"

    rows = [f"# Packaged hot paths · Kotlin {version} · {profile}", "",
            "ASM lists sites in the source method. JMH GC includes the calls it makes and observes JIT effects. "
            "Intervals use independent JVM fork means at 95%. A single fork has no interval.", "",
            "| Fixture | Method | ASM sites | JMH B/op | JMH ns/op |",
            "| --- | --- | --- | ---: | ---: |"]
    for mode, summary in summaries.items():
        for site, data in summary["jmh"]["measurements"].items():
            allocations = ", ".join(item.split()[0] for item in summary["hotPaths"][site]) or "none"
            rows.append(f"| {mode} | `{site.split('(')[0]}` | {allocations} | "
                        f"{estimate(data['bytesPerOp'], data['bytesCI95'])} | "
                        f"{estimate(data['nsPerOp'], data['nsCI95'])} |")
    return "\n".join(rows) + "\n"
