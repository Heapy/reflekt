"""Independent, source-mapped mutation campaign over the actual DevKit compiler JAR."""
from argparse import ArgumentParser
from collections import Counter
import csv
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from compiler_mutation.evidence import GATE_HELP, assessment, combine, controls, decide, execute, save, score
from compiler_mutation.plan import ROOT, TOOLS, VERSIONS, digest, file_hash, java_tools, plan, write_selection, write_source_tables
from compiler_mutation.runner import Payload, SOURCES, prepare_inputs
from compiler_profile_hybrid import check_preferences


def inputs(path):
    data = json.loads(path.read_text())
    if set(data) != set(VERSIONS):
        raise ValueError(f"Expected both K2 versions in {path}")
    classes = {}
    for version, row in data.items():
        if set(row) != {"compiler", "full", "runtime", "dsl"}:
            raise ValueError(f"Unexpected classpaths for {version}")
        for kind, value in row.items():
            jars = [Path(p) for p in value.split(os.pathsep)]
            names = [p.name for p in jars]
            if not all(p.is_absolute() and p.is_file() for p in jars):
                raise ValueError(f"Missing files for {version} {kind}")
            if kind == "compiler":
                classes[version], = [p for p in jars if p.name == f"kotlin-compiler-embeddable-{version}.jar"]
            elif kind == "dsl":
                if len(names) != 1 or not names[0].startswith("reflekt-dsl-"):
                    raise ValueError(f"Unexpected DSL: {names}")
            elif kind == "full":
                if set(names) != {f"kotlin-stdlib-{version}.jar", f"kotlin-reflect-{version}.jar"}:
                    raise ValueError(f"Unexpected oracle libraries: {names}")
            elif (len(jars) != 3 or f"kotlin-stdlib-{version}.jar" not in names or
                  not all(any(name.startswith("reflekt-" + module + "-") for name in names) for module in ("core", "runtime"))):
                raise ValueError(f"Unexpected application libraries: {names}")
    return data, classes[VERSIONS[-1]]


DEFAULT_TIMEOUT = 90


def execution(timeout):
    """Pin the JVM that runs K2 and the application without recording worker paths or environment options."""
    if type(timeout) is not int or timeout <= 0:
        raise ValueError("Expected a positive timeout in seconds")
    output = subprocess.check_output(["java", "-XshowSettings:properties", "-version"],
                                     stderr=subprocess.STDOUT, text=True, timeout=30)
    keys = {"java.runtime.version", "java.vendor", "java.vm.name", "java.vm.version", "os.name", "os.arch"}
    java = {}
    for line in output.splitlines():
        key, _, value = line.strip().partition(" = ")
        if key in keys and value:
            java[key] = value
    if java.keys() != keys:
        raise ValueError("Could not identify the Java runtime")
    return dict(timeout=timeout, java=java)


def build_plan(jar, paths, compiler, work, kind, timeout=DEFAULT_TIMEOUT):
    java_tools(jar, compiler, work)
    sources = [*SOURCES, TOOLS / "Library.kt", Path(__file__).resolve(), *TOOLS.glob("*.java"), *TOOLS.glob("*.py"),
               *(ROOT / "integration" / name for name in ("decision_trace.py", "mode_diagnostics.py", "mutation.py"))]
    result = plan(jar, work, kind, sources)
    if timeout is not None:
        result["execution"] = execution(timeout)
    result["classpath"] = {version: {name: [file_hash(Path(p)) for p in path.split(os.pathsep)]
                                      for name, path in row.items()} for version, row in paths.items()}
    return result


def selection(plan_data, shard, shards):
    chosen = plan_data["selected"]
    if not 0 <= shard < shards <= len(chosen) or len(chosen) != len(set(chosen)):
        raise ValueError("Invalid partition or duplicate site")
    return {i: chosen[i] for i in range(shard, len(chosen), shards)}


def table(path, plan_data, rows):
    write_source_tables(path.parent, plan_data)
    groups = {r["id"]: r for r in rows}
    chosen = set(plan_data["selected"])
    with path.open("w", newline="") as stream:
        writer = csv.writer(stream, delimiter="\t")
        writer.writerow(["id", "status", *VERSIONS, "operation", "owner", "method", "descriptor", "source",
                         "bytecode_line", "opcode", "occurrence", "witness"])
        for site in plan_data["sites"]:
            key = site["id"]
            group = groups.get(key)
            status = "selected" if key in chosen else ("unsampled" if site["scope"] == "body" else site["scope"])
            targets = site["targets"]
            loc = sorted({f"{t['path']}:{t['line']}" for t in targets.values()})
            line = site["bytecode_line"]
            if line is None:
                line = ", ".join(f"{v}:{targets[v]['bytecode_line']}" for v in VERSIONS)
            detail = group["versions"] if group else {}
            witnesses = sorted({w for ver in detail.values() for w in ver.get("witnesses", {})})
            writer.writerow([key, group["status"] if group else status,
                             *[detail.get(v, {}).get("status", "") for v in VERSIONS],
                             site["operation"], site["owner"], site["method"], site["descriptor"],
                             ", ".join(loc), line, site["opcode"], site["occurrence"], ", ".join(witnesses)])


def part_folder(root, shard, shards):
    return root / f"part-{shard:04}-of-{shards:04}"


def run(plan_data, out, paths, compiler, jar, work, shard, shards):
    timeout = plan_data["execution"]["timeout"]
    portion = selection(plan_data, shard, shards)
    sites = {s["id"]: s for s in plan_data["sites"]}
    folder = part_folder(out, shard, shards)
    folder.mkdir()
    requested = work / "selection.tsv"
    write_selection(plan_data, requested, portion)
    java_tools(jar, compiler, work, requested)
    payload = Payload(jar, work)
    variant = work / "variant.jar"
    paths = prepare_inputs(paths, work)
    baseline = {}
    for version, cp in paths.items():
        payload.write(version, variant)
        for tag, plugin in (("oracle", None), ("control", jar), ("coverage", variant)):
            execute(cp, folder / version / tag, plugin, timeout, keep=tag == "control")
        baseline[version] = controls(folder / version, len(plan_data["selected"]))
        print(f"{version} reached {len(baseline[version][1])}/{len(plan_data['selected'])} sites", flush=True)
    for slot, key in portion.items():
        owner = sites[key]["owner"]
        for version, cp in paths.items():
            if slot in baseline[version][1]:
                payload.write(version, variant, slot, owner)
                execute(cp, folder / version / key / "marked", variant, timeout)

        def repeat(version, plain, scenario):
            payload.write(version, variant, slot, owner, "plain")
            execute(paths[version], plain, variant, timeout, scenario=scenario, reference=folder / version / "control")

        results = decide(folder, baseline, slot, key, repeat=repeat)
        print(slot, key, combine(results), *(r["status"] for r in results.values()), flush=True)
    save(folder / "part.json", replay(plan_data, out, shard, shards))


def replay(plan_data, out, shard, shards):
    folder = part_folder(out, shard, shards)
    subset = selection(plan_data, shard, shards)
    baseline = {}
    for version in VERSIONS:
        target = folder / version
        control, reached = controls(target, len(plan_data["selected"]))
        expected = {"oracle", "control", "coverage"} | {key for slot, key in subset.items() if slot in reached}
        if {p.name for p in target.iterdir()} != expected:
            raise ValueError(f"Unexpected or missing trial evidence in {target}")
        baseline[version] = control, reached
    rows = []
    for slot, key in subset.items():
        details = decide(folder, baseline, slot, key)
        rows.append(dict(id=key, status=combine(details), versions=details))
    return dict(plan=digest(plan_data), controls=digest(baseline), execution=plan_data["execution"],
                index=shard, shards=shards, rows=rows)


def aggregate(plan_data, parts):
    expected = plan_data["selected"]
    signature = digest(plan_data)
    if not parts or len({p["controls"] for p in parts}) != 1:
        raise ValueError("Missing or inconsistent campaign controls")
    merged = []
    for i, part in enumerate(parts):
        if not plan_data.get("execution") or part.get("execution") != plan_data["execution"]:
            raise ValueError(f"Missing or inconsistent campaign JDK or timeout in shard {i}")
        if (part["plan"] != signature or part["index"] != i or part["shards"] != len(parts) or
                [row["id"] for row in part["rows"]] != list(selection(plan_data, i, len(parts)).values())):
            raise ValueError(f"Stale, missing, duplicated or misplaced rows in shard {i}")
        for row in part["rows"]:
            if row["status"] != combine(row["versions"]):
                raise ValueError(f"Unjustified status for {row['id']}")
            merged.append(row)
    merged.sort(key=lambda r: r["id"])
    if [row["id"] for row in merged] != expected:
        raise ValueError("Incomplete campaign")
    return merged


def merge(plan_data, out, shards, gate):
    if gate and plan_data["population"] != "full":
        raise ValueError("Only a complete census can enforce a compiler score")
    full = plan_data["population"] == "full"
    if full and (plan_data["versions"] != list(VERSIONS) or
                 plan_data["selected"] != sorted(s["id"] for s in plan_data["sites"] if s["scope"] == "body")):
        raise ValueError("Expected every paired compiler body in the census")
    expected = {part_folder(out, shard, shards) for shard in range(shards)}
    if set(out.glob("part-*")) != expected:
        raise ValueError("Unexpected or missing shard directory")
    parts = []
    for shard in range(shards):
        folder = part_folder(out, shard, shards)
        raw = replay(plan_data, out, shard, shards)
        if raw != json.loads((folder / "part.json").read_text()):
            raise ValueError(f"Recorded outcomes disagree with the replay in {folder}")
        parts.append(raw)
    rows = aggregate(plan_data, parts)
    summary = score(rows, len(plan_data["selected"]))
    sites = {s["id"]: s for s in plan_data["sites"]}
    by_target = {v: score([r["versions"][v] for r in rows], len(rows)) for v in VERSIONS}
    by_group = {field: {key: dict(Counter(r["status"] for r in rows if sites[r["id"]][field] == key))
                        for key in sorted({sites[r["id"]][field] for r in rows})}
                for field in ("area", "operation")}
    broken = summary["harness_error"] + summary["unstable"]
    grade = assessment(summary["denominator"], summary["killed"], eligible=full, blocked=bool(broken))
    report = dict(population=plan_data["population"], plan=digest(plan_data), result=summary, current_score=grade,
                  execution=plan_data["execution"],
                  total_applicable=sum(s["scope"] == "body" for s in sites.values()),
                  compiler=plan_data["compiler"], controls=parts[0]["controls"], by_target=by_target, **by_group)
    save(out / "summary.json", report)
    save(out / "results.json", rows)
    table(out / "inventory.tsv", plan_data, rows)
    print(json.dumps(dict(result=summary, current_score=grade), indent=2))
    return int(bool(broken or gate and not grade["passed"]))


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("plan", "run", "merge"))
    parser.add_argument("--population", choices=("pilot", "full"), default="pilot")
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--shard", type=int, default=0)
    parser.add_argument("--shards", type=int, default=1)
    parser.add_argument("--timeout", type=int, default=DEFAULT_TIMEOUT)
    parser.add_argument("--gate", action="store_true", help=GATE_HELP)
    args = parser.parse_args()
    if args.gate and (args.population != "full" or args.action != "merge"):
        parser.error("--gate requires merge --population full")
    if args.timeout <= 0:
        parser.error("Expected a positive timeout in seconds")
    paths, compiler = inputs(args.inputs)
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    jar = args.jar.resolve()
    with TemporaryDirectory(prefix="compiler-campaign-", dir=out) as tmp:
        work = Path(tmp)
        calculated = build_plan(jar, paths, compiler, work, args.population, args.timeout)
        original = out / "plan.json"
        if args.action == "plan":
            if original.exists() or any(out.glob("part-*")):
                parser.error("Use a fresh output directory for a new plan")
            if args.population == "full":
                check_preferences(calculated["sites"])
            save(original, calculated)
            table(out / "inventory.tsv", calculated, [])
            (out / "methods.tsv").write_text("version\towner\tmethod\tdescriptor\tscope\tsource\tcandidates\n"
                                             + "\n".join(calculated["methods"]) + "\n")
            print(f"{digest(calculated)} {len(calculated['selected'])} selected")
            return 0
        if not original.exists() or calculated != json.loads(original.read_text()):
            raise ValueError("The plan must be regenerated from exactly the same control JAR, sources, tools, JDK and timeout")
        if args.action == "run":
            run(calculated, out, paths, compiler, jar, work, args.shard, args.shards)
            return 0
        return merge(calculated, out, args.shards, args.gate)


if __name__ == "__main__":
    raise SystemExit(main())
