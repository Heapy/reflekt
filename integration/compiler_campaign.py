"""Independent, source-mapped mutation campaign over the actual DevKit compiler JAR."""
from argparse import ArgumentParser
from collections import Counter
import csv
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory

from compiler_mutation.evidence import classify, combine, controls, decide, execute, read, save, score
from compiler_mutation.plan import ROOT, TOOLS, VERSIONS, digest, file_hash, java_tools, plan, write_selection
from compiler_mutation.runner import Payload, SOURCES, prepare_inputs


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


def build_plan(jar, paths, compiler, work, kind):
    java_tools(jar, compiler, work)
    sources = [*SOURCES, TOOLS / "Library.kt", Path(__file__).resolve(), *TOOLS.glob("*.java"), *TOOLS.glob("*.py"),
               *(ROOT / "integration" / name for name in ("decision_trace.py", "mode_diagnostics.py", "mutation.py"))]
    result = plan(jar, work, kind, sources)
    result["classpath"] = {version: {name: [file_hash(Path(p)) for p in path.split(os.pathsep)]
                                      for name, path in row.items()} for version, row in paths.items()}
    return result


def selection(plan_data, shard, shards):
    chosen = plan_data["selected"]
    if not 0 <= shard < shards <= len(chosen) or len(chosen) != len(set(chosen)):
        raise ValueError("Invalid partition or duplicate site")
    return {i: chosen[i] for i in range(shard, len(chosen), shards)}


def table(path, plan_data, rows):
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
            detail = group["versions"] if group else {}
            witnesses = sorted({w for ver in detail.values() for w in ver.get("witnesses", {})})
            writer.writerow([key, group["status"] if group else status,
                             *[detail.get(v, {}).get("status", "") for v in VERSIONS],
                             site["operation"], site["owner"], site["method"], site["descriptor"],
                             ", ".join(loc), site["bytecode_line"], site["opcode"], site["occurrence"], ", ".join(witnesses)])


def part_folder(root, shard, shards):
    return root / f"part-{shard:04}-of-{shards:04}"


def run(plan_data, out, paths, compiler, jar, work, shard, shards, timeout):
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
        results = {}
        for version, cp in paths.items():
            control, reached = baseline[version]
            trial = folder / version / key
            if slot in reached:
                payload.write(version, variant, slot, sites[key]["owner"])
                execute(cp, trial / "marked", variant, timeout)
                observed = read(trial / "marked", "marked", slot)
                preliminary = classify(control, observed)
                if preliminary["status"] == "repeat":
                    payload.write(version, variant, slot, sites[key]["owner"], "plain")
                    execute(cp, trial / "plain", variant, timeout, scenario=preliminary["scenario"],
                            reference=folder / version / "control")
            results[version] = decide(trial, control, reached, slot)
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
        details = {v: decide(folder / v / key, *baseline[v], slot) for v in VERSIONS}
        rows.append(dict(id=key, status=combine(details), versions=details))
    return dict(plan=digest(plan_data), controls=digest(baseline), index=shard, shards=shards, rows=rows)


def aggregate(plan_data, parts):
    expected = plan_data["selected"]
    signature = digest(plan_data)
    if not parts or len({p["controls"] for p in parts}) != 1:
        raise ValueError("Missing or inconsistent campaign controls")
    merged = []
    for i, part in enumerate(parts):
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
    report = dict(population=plan_data["population"], plan=digest(plan_data), result=summary,
                  total_applicable=sum(s["scope"] == "body" for s in sites.values()),
                  compiler=plan_data["compiler"], controls=parts[0]["controls"], by_target=by_target, **by_group)
    save(out / "summary.json", report)
    save(out / "results.json", rows)
    table(out / "inventory.tsv", plan_data, rows)
    print(json.dumps(summary, indent=2))
    broken = summary["harness_error"] + summary["unstable"]
    return int(bool(broken or gate and 100 * summary["killed"] < 85 * summary["denominator"]))


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("plan", "run", "merge"))
    parser.add_argument("--population", choices=("pilot", "full"), default="pilot")
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--shard", type=int, default=0)
    parser.add_argument("--shards", type=int, default=1)
    parser.add_argument("--timeout", type=int, default=90)
    parser.add_argument("--gate", action="store_true")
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
        calculated = build_plan(jar, paths, compiler, work, args.population)
        original = out / "plan.json"
        if args.action == "plan":
            if original.exists() or any(out.glob("part-*")):
                parser.error("Use a fresh output directory for a new plan")
            save(original, calculated)
            table(out / "inventory.tsv", calculated, [])
            (out / "methods.tsv").write_text("version\towner\tmethod\tdescriptor\tscope\tsource\tcandidates\n"
                                             + "\n".join(calculated["methods"]) + "\n")
            print(f"{digest(calculated)} {len(calculated['selected'])} selected")
            return 0
        if not original.exists() or calculated != json.loads(original.read_text()):
            raise ValueError("The plan must be regenerated from exactly the same control JAR, sources and tools")
        if args.action == "run":
            run(calculated, out, paths, compiler, jar, work, args.shard, args.shards, args.timeout)
            return 0
        return merge(calculated, out, args.shards, args.gate)


if __name__ == "__main__":
    raise SystemExit(main())
