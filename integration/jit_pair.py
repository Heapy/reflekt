"""Collect or replay a sequential, untimed HotSpot 17 comparison with the pre-split runtime."""
import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import re
import shutil
from uuid import uuid4

from benchmark import check_dependencies, endpoints, prepare_api
from benchmark_inputs import (CLASSPATH_PROTOCOL, LEGACY, MODULES, ROOT, consumer, inputs,
                              resolved_jars, verified_sizes, verify_inputs)
from benchmark_runtime_pair import ORIGINAL, SIDES, install_cumulative, matrix_bytecode
from benchmark_workload import dependencies, require_same, workload
from jit_evidence import ENGINES, body_dispatch, collect, inspect, pair_status, verified_manifest
from receiver_order import RECEIVERS

CASES = tuple((engine, n) for engine in ENGINES for n in RECEIVERS)
REPORTS = {"diagnostics.json", "summary.md"}


def check_input(data, side, head):
    expected = set(LEGACY) if side == "before" else {"reflekt-" + name for name in MODULES}
    published = data["published"]
    if (head == ORIGINAL or not re.fullmatch("[a-f0-9]{40}", head)
            or data.get("revision") != (ORIGINAL if side == "before" else head)
            or data.get("dirty") is not False or "prepared" in data
            or type(data.get("classpathProtocol")) is not int or data["classpathProtocol"] != CLASSPATH_PROTOCOL
            or set(published) != expected):
        raise ValueError(f"{side} requires a clean pinned checkout and complete fixture publications")
    for name, item in published.items():
        if (set(item) != {"bytes", "sha256"} or type(item["bytes"]) is not int or item["bytes"] <= 0
                or not re.fullmatch("[a-f0-9]{64}", item["sha256"])):
            raise ValueError(f"Bad {side} publication {name}")


def fixture(project):
    shared = workload(project, "dispatch")
    endpoints(project, max(RECEIVERS), pair=True)
    return dict(shared=shared, receivers=workload(project, "cache"))


def archive_classpath(folder, engine, cp, entries):
    target = folder / "jars" / engine
    target.mkdir(parents=True)
    copies = [shutil.copyfile(path, target / Path(path).name) for path in cp.split(os.pathsep)]
    archived = os.pathsep.join(map(str, copies))
    if resolved_jars(archived) != entries:
        raise ValueError(f"Changed classpath while staging {engine}")
    return archived


def classpath(folder, engine, data, work):
    entries = data["jars"][engine]
    sizes = verified_sizes(entries, data["published"])
    check_dependencies(engine, sizes, allow_legacy=data["side"] == "before")
    # The logs retain the runner's paths. Inspect only the downloaded archive, never those paths.
    paths = data["paths"][engine].split(os.pathsep)
    original = Path(paths[0]).parent
    jars = [Path("jars") / engine / entry["name"] for entry in entries]
    if (not original.is_absolute() or original.name != data["side"] or ".." in original.parts
            or paths != [str(original / "caller"), *(str(original / p) for p in jars)]):
        raise ValueError(f"Unexpected archived classpath for {engine}")
    cp = os.pathsep.join(str(folder / p) for p in jars)
    if resolved_jars(cp) != entries:
        raise ValueError(f"Changed archived JAR for {engine}")
    external = dependencies(work, dict(jars=sizes, classpath=entries), data)
    return dict(dependencies=external, harness=matrix_bytecode(cp, "cache", engine))


def collect_pair(output, baseline, head):
    roots = {"before": baseline.resolve(), "after": ROOT}
    info = {side: inputs(root) for side, root in roots.items()}
    for side in SIDES:
        check_input(info[side], side, head)
    output.mkdir(parents=True)
    pair = uuid4().hex
    with ExitStack() as stack:
        projects = {s: stack.enter_context(consumer("jit-", root)) for s, root in roots.items()}
        install_cumulative(projects, "cache", info)
        work = require_same({s: fixture(p) for s, p in projects.items()})
        paths = {s: {} for s in SIDES}
        # Finish both builds before any diagnostic process. Run the exact archived classpaths.
        for side, project in projects.items():
            for engine in ENGINES:
                cp, artifact = prepare_api(project, engine, True, "receivers", project,
                                           published=info[side]["published"], allow_legacy=side == "before")
                paths[side][engine] = archive_classpath(output / side, engine, cp, artifact["classpath"])
            if workload(project, "cache") != work["receivers"]:
                raise ValueError(f"Changed {side} receiver sources during the build")
        for side in SIDES:
            collect(output / side, CASES, paths[side], dict(**info[side], pair=pair, side=side, workload=work))
        for side, root in roots.items():
            verify_inputs(info[side], root)


def check_runs(rows):
    if ([(r["side"], r["engine"], r["classes"]) for r in rows] !=
            [(s, e, n) for s in SIDES for e, n in CASES]):
        raise ValueError("Missing or repeated diagnostic process")
    seen, previous = set(), 0
    for row in rows:
        process = row["process"]
        if (process["pid"] in seen or process["jdk"] != rows[0]["process"]["jdk"]
                or not previous <= process["startMillis"] < process["endMillis"]):
            raise ValueError("Repeated PID, different JDK or overlapping diagnostic processes")
        seen.add(process["pid"])
        previous = process["endMillis"]


def inspect_pair(output, head):
    if output.is_symlink() or any(p.is_symlink() for p in output.rglob("*")):
        raise ValueError("Unexpected symlink in JIT archive")
    with consumer("jit-replay-") as candidate:
        work = fixture(candidate)
    records, binaries, rows = {}, {}, []
    locations = set()
    for side in SIDES:
        folder = output / side
        data = records[side] = verified_manifest(folder, CASES)
        check_input(data, side, head)
        if (data.get("side") != side or not re.fullmatch("[a-f0-9]{32}", data["pair"])
                or data.get("workload") != work):
            raise ValueError(f"Unpaired {side} collection or different sources")
        binaries[side] = {e: classpath(folder, e, data, work["receivers"]) for e in ENGINES}
        locations.update(Path(cp.split(os.pathsep)[0]).parent.parent for cp in data["paths"].values())
        expected = {"manifest.json", "caller/perf/CallerAllocation.class", "caller/perf/CallerWork.class", *data["files"]}
        expected.update(f"jars/{e}/{j['name']}" for e in ENGINES for j in data["jars"][e])
        if {p.relative_to(folder).as_posix() for p in folder.rglob("*") if p.is_file()} != expected:
            raise ValueError(f"Unexpected files in {side} archive")
        for engine, count in CASES:
            try:
                rows.append(dict(side=side, **inspect(folder, engine, count, data)))
            except ValueError as error:
                raise ValueError(f"{side} {engine}/{count} has insufficient JIT evidence: {error}") from error
    if len(locations) != 1:
        raise ValueError("Diagnostic processes used different workspaces")
    check_runs(rows)
    common = require_same({s: dict(pair=d["pair"], driver=d["driver"], binaries=binaries[s])
                           for s, d in records.items()})
    return dict(verdict="diagnostic-only", before=ORIGINAL, after=head, workload=work, **common, rows=rows)


def summary(report):
    rows = report["rows"]
    lines = ["## HotSpot 17 receiver diagnostics", "",
             f"`{report['before']}` → `{report['after']}` on {rows[0]['vm']}.",
             "Observations only. No timing or budget verdict. G1 counts include setup, warmup and controls.",
             "C2 IDs are process-local. A direct PairRoute call leaves no body profile in the caller.", "",
             "| Revision | Engine | Classes | C2 caller / standalone | PairRoute | Caller body at BCI | "
             "Standalone body at BCI | Worker B/op | G1 pauses |",
             "|---|---|---:|---|---|---|---|---:|---|"]
    for row in rows:
        gc = ", ".join(f"{n} {kind}" for kind, n in row["processPauses"].items())
        lines.append(f"| {row['side']} | {row['engine']} | {row['classes']} | "
                     f"{row['compileId']} / {row['standalone']['compileId']} | {pair_status(row)} | "
                     f"{body_dispatch(row)} | {body_dispatch(row['standalone'])} | "
                     f"{row['bytesPerOp']:g} | {gc} |")
    return "\n".join(lines) + "\n"


def verify_report(path, text, replay):
    if replay:
        if path.read_bytes() != text.encode():
            raise ValueError(f"Changed diagnostic report {path.name}")
    else:
        path.write_text(text)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--after", required=True, help="Full checkout SHA recorded by the workflow")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--baseline", type=Path, help=f"Clean checkout of {ORIGINAL}")
    mode.add_argument("--replay", action="store_true")
    args = parser.parse_args()
    output = args.output.absolute()
    if not args.replay:
        collect_pair(output, args.baseline, args.after)
    if {p.name for p in output.iterdir()} != set(SIDES) | (REPORTS if args.replay else set()):
        raise ValueError("Unexpected or incomplete JIT archive")
    report = inspect_pair(output, args.after)
    verify_report(output / "diagnostics.json", json.dumps(report, indent=2, allow_nan=False) + "\n", args.replay)
    verify_report(output / "summary.md", summary(report), args.replay)
    print(summary(report), end="")


if __name__ == "__main__":
    main()
