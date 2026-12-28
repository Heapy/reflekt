"""JMH workloads for shared handles, arities, real suspensions, metadata and catalog queries."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

import receiver_order
from benchmark import JAVA, PROFILES, endpoints, fork_ci, prepare_api
from benchmark_forks import reported_metrics
from benchmark_inputs import ROOT, consumer, fingerprint, inputs, resolved_jars, verify_inputs
from receiver_order import RECEIVERS

OUTPUT = ROOT / "build/matrix-results"
ENGINES = ("reflekt", "full", "lite", "reflektLite")
SUITES = ("calls", "receivers", "discovery")
THREADS = (1, 4, 16)
MATRIX_PROTOCOL = 1


def arities(project, *, paired=False):
    # Emit ordinary vararg calls, without an extra array copy from a spread operator.
    methods, cases = [], []
    for count in range(11):
        names = [f"v{i}" for i in range(count)]
        parameters = ", ".join(f"{n}: Int" for n in names)
        methods.append(f"    fun m{count}({parameters}) = " + " + ".join(["number", *names]))
        cases.append(f'        {count} -> method.call(target{", input" * count}) as Int')
    source = "main" if paired else "calls"
    proof = "    fun owner() = method.javaClass.name\n" if paired else ""
    (project / f"api-benchmarks/src/{source}/kotlin/perf/Arity.kt").write_text(
        "package perf\n\nclass Methods(val number: Int) {\n" + "\n".join(methods) + "\n}\n\n"
        "internal class Arity(private val count: Int) {\n"
        "    private val target = Methods(456)\n"
        '    private val method = mirror(target.javaClass).members.single { it.name == "m$count" }\n'
        f"{proof}"
        "    fun invoke(input: Int): Int = when (count) {\n" + "\n".join(cases) +
        '\n        else -> error("Invalid arity")\n    }\n}\n'
    )


def expected(suite, engine):
    if suite in ("receivers", "cache"):
        operations = ("invokePair",) if suite == "cache" else ("invoke", "direct", "findAndInvoke", "invokePair")
        return {(f"Receivers.{op}", n) for n in RECEIVERS for op in operations}
    if suite == "discovery":
        return {("Discovery.implementations", None), ("Discovery.annotated", None)}
    cases = {("ArgumentCount.invoke", n) for n in range(11)}
    cases.update({("CallableFeatures.suspended", None), ("CallableFeatures.generic", None)})
    if engine in ("full", "reflekt"):
        cases.add(("AnnotationSearch.find", None))
    return cases


def collect(raw, suite, engine, threads, profile, cases=None):
    def interval(metric):
        return fork_ci(metric["rawData"]) if profile == "standard" else None

    settings = PROFILES[profile]
    pending, rows = set(cases) if cases is not None else expected(suite, engine), []
    for entry in raw:
        if not isinstance(entry, dict) or not isinstance(entry.get("benchmark"), str):
            raise ValueError("Missing JMH benchmark name")
        operation = entry["benchmark"].removeprefix("perf.")
        params = entry.get("params", {})
        if not isinstance(params, dict) or (params and not isinstance(params.get("count"), str)):
            raise ValueError(f"Invalid JMH parameters for {operation}")
        count = int(params["count"]) if params else None
        if (operation, count) not in pending:
            raise ValueError(f"Duplicate or unexpected case {operation} {count}")
        pending.remove((operation, count))
        try:
            metric, allocated = reported_metrics(entry, "perf." + operation, settings, threads=threads, count=count)
        except ValueError as error:
            raise ValueError(f"Inconsistent measurements for {operation}: {error}") from error
        rows.append(dict(operation=operation, count=count, engine=engine, threads=threads, ns=metric["score"],
                         forkCI95=interval(metric), bytes=allocated["score"], bytesCI95=interval(allocated)))
    if pending:
        raise ValueError(f"Missing measurements for {pending}")
    return rows


def jar_paths(folder, entries):
    return [folder / "jars" / item["sha256"] / item["name"] for item in entries]


def archive_jars(folder, cp, entries):
    """Run on the archived binaries. Shared dependencies need only one copy."""
    paths = jar_paths(folder, entries)
    for source, target in zip(cp.split(os.pathsep), paths, strict=True):
        target.parent.mkdir(parents=True, exist_ok=True)
        if not target.exists():
            shutil.copyfile(source, target)
    archived = os.pathsep.join(map(str, paths))
    if resolved_jars(archived) != entries:
        raise ValueError("Archived JMH classpath differs from the prepared binaries")
    return archived


def command(classpath, cases, threads, profile, target):
    forks, warmups, iterations, duration, _ = PROFILES[profile]
    operations = sorted({re.escape(case) for case, _ in cases})
    expression = r"^perf\.(" + "|".join(operations) + r")$"
    return [*JAVA, "-cp", classpath, "org.openjdk.jmh.Main", expression, "-foe", "true",
            "-wi", str(warmups), "-i", str(iterations), "-f", str(forks), "-t", str(threads),
            "-w", duration, "-r", duration, "-prof", "gc", "-rf", "json", "-rff", str(target)]


def jmh(classpath, suite, engine, threads, profile, folder, cases=None, *, launches=None):
    target = folder / f"{engine}-{threads}.json"
    if cases is None:
        cases = expected(suite, engine)
    argv = command(classpath, cases, threads, profile, target)
    subprocess.run(argv, check=True)
    if launches is not None:
        launches.append(dict(argv=argv, raw=fingerprint(target)))
    return collect(json.loads(target.read_text()), suite, engine, threads, profile, cases)


def verify_orders(folder, report):
    suites = {name.partition("-")[0] for name in report["artifacts"] if name.startswith(("cache-", "receivers-"))}
    engines = report.get("receiverEngines", ())
    if len(suites) != 1 or not engines or len(set(engines)) != len(engines) or not set(engines) <= set(ENGINES):
        raise ValueError("Missing or invalid receiver matrix selection")
    suite, = suites
    artifacts = {name.removeprefix(suite + "-"): item for name, item in report["artifacts"].items()
                 if name.startswith(suite + "-")}
    receiver_order.verify(folder / suite, report.get("receiverOrder"), artifacts, engines)


def render_summary(report):
    lines = ["# Extended JVM measurements", "", f"Revision {report['revision']}, {report['profile']} run, dirty checkout {report['dirty']}", "",
             "Only a clean standard run is suitable for comparison. Each receiver group shares callable handles.",
             "Times are per thread. Standard runs show 95% intervals across JVM forks for time and allocation.", "",
             "| Operation | Argument or receiver count | Threads | Engine | ns/op | ±95% | B/op | ±95% |",
             "| --- | ---: | ---: | --- | ---: | ---: | ---: | ---: |"]
    for row in sorted(report["results"], key=lambda r: (r["operation"], r["count"], r["threads"], r["engine"])):
        error = "-" if row["forkCI95"] is None else f"{row['forkCI95']:.2f}"
        allocation_error = "-" if row["bytesCI95"] is None else f"{row['bytesCI95']:.4g}"
        count = "-" if row["count"] is None else row["count"]
        lines.append(f"| {row['operation']} | {count} | {row['threads']} | {row['engine']} | "
                     f"{row['ns']:.2f} | {error} | {row['bytes']:.6g} | {allocation_error} |")
    return "\n".join(lines) + "\n"


def summary(report):
    if any(k.startswith(("cache-", "receivers-")) for k in report["artifacts"]):
        verify_orders(OUTPUT, report)
    (OUTPUT / "summary.md").write_text(render_summary(report))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=["all", "cache", *SUITES], default="all")
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    parser.add_argument("--engines", nargs="+", choices=ENGINES, default=ENGINES)
    parser.add_argument("--threads", nargs="+", type=int, choices=THREADS, default=THREADS)
    parser.add_argument("--verify-order", type=Path, help="Check archived receiver order without starting JMH")
    args = parser.parse_args()
    if args.verify_order:
        verify_orders(args.verify_order, json.loads((args.verify_order / "measurements.json").read_text()))
        return
    suites = SUITES if args.suite == "all" else (args.suite,)
    if "discovery" in suites and "reflekt" not in args.engines:
        parser.error("Catalog discovery requires the reflekt engine")
    if len(set(args.threads)) != len(args.threads) or len(set(args.engines)) != len(args.engines):
        parser.error("Choose each engine or thread count only once")
    report = dict(**inputs(), profile=args.profile, settings=PROFILES[args.profile], results=[], artifacts={})
    if (args.profile == "standard" and suites == SUITES and tuple(args.engines) == ENGINES
            and tuple(args.threads) == THREADS):
        report.update(matrixProtocol=MATRIX_PROTOCOL, launches=[])
    for suite in suites:
        directory = OUTPUT / suite
        directory.mkdir(parents=True, exist_ok=True)
        matrix = "receivers" if suite == "cache" else suite
        with consumer("matrix-") as project:
            if suite == "calls":
                arities(project)
            else:
                endpoints(project, max(RECEIVERS), annotated=suite == "discovery", pair=matrix == "receivers")
            engines = ("reflekt",) if suite == "discovery" else args.engines
            # Gradle uses one build directory per engine. Resolve all dependencies before starting JMH.
            classpaths = {}
            for engine in engines:
                cp, size = prepare_api(project, engine, suite != "calls", matrix, directory,
                                       published=report["published"])
                if "matrixProtocol" in report:
                    cp = archive_jars(OUTPUT, cp, size["classpath"])
                    size["bytecode"] = fingerprint(directory / f"{engine}.bytecode.txt")
                report["artifacts"][f"{suite}-{engine}"] = size
                classpaths[engine] = cp
            if matrix == "receivers":
                artifacts = {e: report["artifacts"][f"{suite}-{e}"] for e in engines}
                report["receiverEngines"] = list(engines)
                report["receiverOrder"] = receiver_order.capture(directory, classpaths, artifacts)
            for engine, cp in classpaths.items():
                for threads in args.threads if matrix == "receivers" else [1]:
                    report["results"].extend(jmh(cp, suite, engine, threads, args.profile, directory,
                                                 launches=report.get("launches")))
                    verify_inputs(report)
                    (OUTPUT / "measurements.json").write_text(json.dumps(report, indent=2, allow_nan=False))
                    summary(report)


if __name__ == "__main__":
    main()
