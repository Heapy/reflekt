"""Replay a complete standard JVM matrix from one revision without starting a JVM."""
import argparse
import os
from pathlib import Path
import re
from zipfile import BadZipFile, ZipFile

from benchmark import PROFILES, check_call_sites, check_dependencies, index_entries
from benchmark_inputs import ROOT, check_input, fingerprint, resolved_jars
from benchmark_matrix import (ENGINES, MATRIX_PROTOCOL, SUITES, THREADS, collect, command, expected, jar_paths,
                              render_summary, verify_orders)
from benchmark_workload import compiler, dependencies
from memory_evidence import raw_json, same


def check_binary(folder, entries, index_size, cases, files):
    paths = jar_paths(folder, entries)
    files.update(paths)
    if resolved_jars(os.pathsep.join(map(str, paths))) != entries:
        raise ValueError(f"Different archived classpath for {paths[0]}")
    with ZipFile(paths[0]) as jar:
        harness = {f"perf/jmh_generated/{name.replace('.', '_')}_jmhTest.class" for name, _ in cases}
        if (not harness.issubset(jar.namelist())
                or sum(item.compress_size for item in index_entries(jar)) != index_size):
            raise ValueError(f"Missing JMH harness or different generated index for {paths[0]}")


def check_artifact(folder, report, suite, engine, work, legacy, files):
    artifact = report["artifacts"][f"{suite}-{engine}"]
    fields = {"jars", "classpath", "indexCompressedBytes"}
    if set(artifact) != (fields if legacy else fields | {"bytecode"}):
        raise ValueError(f"Unexpected matrix artifact fields in {suite}-{engine}")
    code = folder / suite / f"{engine}.bytecode.txt"
    files.add(code)
    bytecode = code.read_text()
    source = {"calls": "Arity", "receivers": "PairRoute", "discovery": "DiscoveryKt"}[suite]
    if f"class perf.{source} " not in bytecode or ("getLiteKClass:" in bytecode) != (engine == "lite"):
        raise ValueError(f"Wrong matrix workload or adapter for {code}")
    check_call_sites(engine, suite != "calls", suite, bytecode)
    dependencies(work, artifact, report)
    jars, entries = artifact["jars"], artifact["classpath"]
    check_dependencies(engine, jars, matrix=suite)
    size = artifact["indexCompressedBytes"]
    if (type(size) is not int or not 0 <= size < entries[0]["bytes"] or (size > 0) != engine.startswith("reflekt")
            or "jmh-core-1.37.jar" not in jars or list(jars) != [e["name"] for e in entries]
            or any(e["bytes"] <= 0 for e in entries)):
        raise ValueError(f"Unexpected index or classpath for {suite}-{engine}")
    if not legacy:
        same(artifact["bytecode"], fingerprint(code), code)
        check_binary(folder, entries, size, expected(suite, engine), files)
    return entries


def inspect(folder, after, legacy):
    if type(legacy) is not bool:
        raise ValueError("Specify the archive protocol explicitly")
    if folder.is_symlink() or any(p.is_symlink() for p in folder.rglob("*")):
        raise ValueError("Unexpected symlink in matrix archive")
    report = raw_json(folder / "measurements.json")
    check_input(report, "after", after)
    same(report["profile"], "standard", "matrix profile")
    same(report["settings"], PROFILES["standard"], "matrix settings")
    same(report["receiverEngines"], ENGINES, "receiver engines")
    if legacy:
        if "matrixProtocol" in report or "launches" in report:
            raise ValueError("Legacy replay is only for archives without recorded commands")
    else:
        same(report.get("matrixProtocol"), MATRIX_PROTOCOL, "matrix protocol")
    cpu = folder / "cpu.txt"
    if not re.search(r"^Model name:[ \t]+\S", cpu.read_text(), re.M):
        raise ValueError("Missing matrix processor identity")
    files = {cpu, folder / "summary.md", folder / "measurements.json"}
    files.update(folder / "receivers" / f"{engine}.order" for engine in ENGINES)
    verify_orders(folder, report)

    # Reconstruct the schedule from the harness, never from the observed engines or files.
    work = dict(kotlin=compiler((ROOT / "integration/settings.gradle.kts").read_bytes()))
    artifacts, paths, binaries, rows, launches = set(), {}, {}, [], []
    origin = jvm = None
    for suite in SUITES:
        for engine in ("reflekt",) if suite == "discovery" else ENGINES:
            artifacts.add(f"{suite}-{engine}")
            entries = check_artifact(folder, report, suite, engine, work, legacy, files)
            for entry in entries[1:]:
                same(entry, binaries.setdefault(entry["name"], entry), "shared JVM dependency")
            runtime = [e for e in entries[1:] if not e["name"].startswith("reflekt-dsl-")]
            same(runtime, paths.setdefault(engine, runtime), f"{engine} runtime across workloads")
            for threads in THREADS if suite == "receivers" else (1,):
                target = Path(suite) / f"{engine}-{threads}.json"
                files.add(folder / target)
                if not legacy:
                    # Recover the runner root only to compare argv. Read files exclusively from the archive.
                    if origin is None:
                        origin = Path(report["launches"][0]["argv"][-1]).parents[1]
                        if not origin.is_absolute() or ".." in origin.parts:
                            raise ValueError("Invalid JMH result path")
                    cp = os.pathsep.join(map(str, jar_paths(origin, entries)))
                    argv = command(cp, expected(suite, engine), threads, "standard", origin / target)
                    launches.append(dict(argv=argv, raw=fingerprint(folder / target)))
                raw = raw_json(folder / target)
                for entry in raw:
                    runtime_id = tuple(entry[field] for field in ("jvm", "jdkVersion", "vmName", "vmVersion"))
                    if (not all(isinstance(s, str) and s.strip() for s in runtime_id)
                            or not runtime_id[1].startswith("17.") or jvm not in (None, runtime_id)):
                        raise ValueError(f"Inconsistent JMH JVM in {target}")
                    jvm = runtime_id
                rows.extend(collect(raw, suite, engine, threads, "standard"))
    if artifacts != set(report["artifacts"]) or files != {p for p in folder.rglob("*") if p.is_file()}:
        raise ValueError("Missing or unexpected matrix artifact")
    if not legacy:
        same(report["launches"], launches, "JMH commands or raw file fingerprints")
    same(report["results"], rows, "matrix results")
    if (folder / "summary.md").read_bytes() != render_summary(report).encode():
        raise ValueError("Matrix summary differs from raw JMH data")
    return report


def replay(folder: Path, after: str, *, legacy: bool = False) -> dict:
    """Legacy archives contain JMH settings and classpath manifests, without argv or JAR bytes."""
    try:
        return inspect(folder, after, legacy)
    except (OSError, KeyError, TypeError, IndexError, AttributeError, RuntimeError, BadZipFile, OverflowError) as error:
        raise ValueError(f"Invalid standard JVM matrix in {folder}: {error}") from error


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--replay", type=Path, required=True)
    parser.add_argument("--after", required=True, help="Expected complete commit ID")
    parser.add_argument("--legacy", action="store_true", help="Replay historical data without argv or archived JARs")
    args = parser.parse_args()
    try:
        report = replay(args.replay, args.after, legacy=args.legacy)
    except ValueError as error:
        parser.error(str(error))
    print(f"Verified {len(report['results'])} matrix rows at {report['revision']}")
    if args.legacy:
        print("Legacy archive: exact commands and JAR contents were not recorded.")


if __name__ == "__main__":
    main()
