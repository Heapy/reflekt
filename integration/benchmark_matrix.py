"""JMH workloads for shared handles, arities, real suspensions, metadata and catalog queries."""
import argparse
import json
from math import isfinite, sqrt
from pathlib import Path
import re
from statistics import mean, stdev
import subprocess

import receiver_order
from benchmark import JAVA, PROFILES, endpoints, prepare_api
from benchmark_inputs import ROOT, consumer, inputs, verify_inputs
from receiver_order import RECEIVERS

OUTPUT = ROOT / "build/matrix-results"
ENGINES = ("reflekt", "full", "lite", "reflektLite")
SUITES = ("calls", "receivers", "discovery")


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
    forks, warmups, iterations, _, _ = PROFILES[profile]
    pending, rows = set(cases) if cases is not None else expected(suite, engine), []
    for entry in raw:
        operation = entry["benchmark"].removeprefix("perf.")
        param = entry.get("params", {}).get("count")
        count = int(param) if param is not None else None
        if (operation, count) not in pending:
            raise ValueError(f"Duplicate or unexpected case {operation} {count}")
        pending.remove((operation, count))
        metric = entry["primaryMetric"]
        samples = metric["rawData"]
        time = metric["score"]
        allocated = entry["secondaryMetrics"]["gc.alloc.rate.norm"]
        if (len(samples) != forks or any(len(fork) != iterations for fork in samples)
                or entry["warmupIterations"] != warmups or entry["threads"] != threads or entry["mode"] != "avgt"
                or metric["scoreUnit"] != "ns/op" or allocated["scoreUnit"] != "B/op"
                or not isfinite(time) or not isfinite(allocated["score"])):
            raise ValueError(f"Inconsistent measurements for {operation}")
        ci = 4.302652729911275 * stdev(map(mean, samples)) / sqrt(3) if forks == 3 else None
        rows.append(dict(operation=operation, count=count, engine=engine, threads=threads, ns=time,
                         forkCI95=ci, bytes=allocated["score"]))
    if pending:
        raise ValueError(f"Missing measurements for {pending}")
    return rows


def jmh(classpath, suite, engine, threads, profile, folder, cases=None):
    forks, warmups, iterations, duration, _ = PROFILES[profile]
    target = folder / f"{engine}-{threads}.json"
    if cases is None:
        cases = expected(suite, engine)
    operations = sorted({re.escape(case) for case, _ in cases})
    expression = r"^perf\.(" + "|".join(operations) + r")$"
    subprocess.run([*JAVA, "-cp", classpath, "org.openjdk.jmh.Main", expression, "-foe", "true",
                    "-wi", str(warmups), "-i", str(iterations), "-f", str(forks), "-t", str(threads),
                    "-w", duration, "-r", duration, "-prof", "gc", "-rf", "json", "-rff", target], check=True)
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


def summary(report):
    if any(k.startswith(("cache-", "receivers-")) for k in report["artifacts"]):
        verify_orders(OUTPUT, report)
    lines = ["# Extended JVM measurements", "", f"Revision {report['revision']}, {report['profile']} run, dirty checkout {report['dirty']}", "",
             "Only a clean standard run is suitable for comparison. Each receiver group shares callable handles.",
             "Times are per thread, with a 95% interval across JVM forks for standard runs.", "",
             "| Operation | Argument or receiver count | Threads | Engine | ns/op | ±95% | B/op |",
             "| --- | ---: | ---: | --- | ---: | ---: | ---: |"]
    for row in sorted(report["results"], key=lambda r: (r["operation"], r["count"], r["threads"], r["engine"])):
        error = "-" if row["forkCI95"] is None else f"{row['forkCI95']:.2f}"
        count = "-" if row["count"] is None else row["count"]
        lines.append(f"| {row['operation']} | {count} | {row['threads']} | {row['engine']} | "
                     f"{row['ns']:.2f} | {error} | {row['bytes']:.1f} |")
    (OUTPUT / "summary.md").write_text("\n".join(lines) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=["all", "cache", *SUITES], default="all")
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    parser.add_argument("--engines", nargs="+", choices=ENGINES, default=ENGINES)
    parser.add_argument("--threads", nargs="+", type=int, choices=[1, 4, 16], default=[1, 4, 16])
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
                report["artifacts"][f"{suite}-{engine}"] = size
                classpaths[engine] = cp
            if matrix == "receivers":
                artifacts = {e: report["artifacts"][f"{suite}-{e}"] for e in engines}
                report["receiverEngines"] = list(engines)
                report["receiverOrder"] = receiver_order.capture(directory, classpaths, artifacts)
            for engine, cp in classpaths.items():
                for threads in args.threads if matrix == "receivers" else [1]:
                    report["results"].extend(jmh(cp, suite, engine, threads, args.profile, directory))
                    verify_inputs(report)
                    (OUTPUT / "measurements.json").write_text(json.dumps(report, indent=2, allow_nan=False))
                    summary(report)


if __name__ == "__main__":
    main()
