"""Classify DevKit branch continuations for input design. No compiler execution or scoring."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
import json
import os
from pathlib import Path
import subprocess

from compiler_mutation.plan import TOOLS, VERSIONS, digest, file_hash

BRANCHES = {"boolean-test", "zero-test", "null-test", "range-test", "identity-test"}
KINDS = {"target_throws", "fallthrough_throws", "both_throw", "same_destination", "iterator", "other"}


def branches(lines):
    paths = {}
    for line in lines:
        version, owner, method, descriptor, index, opcode, kind = line.split("\t")
        key = version, owner, method, descriptor, int(index), int(opcode)
        if key in paths or kind not in KINDS:
            raise ValueError(f"Duplicate or invalid branch record {key}")
        paths[key] = kind
    return paths


def classify(plan, paths, gaps=None):
    """Match both instruction offsets. Preserve disagreement and keep every body in the plan."""
    pin = digest(plan)
    bodies = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS)
            or not bodies or sorted(bodies) != plan["selected"]):
        raise ValueError("Expected a complete paired body inventory")
    unmatched = {}
    if gaps is not None:
        unmatched = {r["id"]: r for r in gaps["sites"]}
        if (gaps["purpose"] != "survivor-triage-no-score" or gaps["plan"] != pin
                or len(bodies) != gaps["denominator"] or len(unmatched) != gaps["uncredited"]
                or len(unmatched) != len(gaps["sites"]) or not unmatched.keys() <= bodies.keys()):
            raise ValueError("Mismatched survivor report")
    sites = []
    counts = defaultdict(Counter)
    for key, site in bodies.items():
        if site["operation"] not in BRANCHES:
            continue
        kinds = {}
        for version in VERSIONS:
            where = site["targets"][version]
            position = (version, site["owner"], site["method"], site["descriptor"], where["instruction"], site["opcode"])
            if position not in paths:
                raise ValueError(f"Missing original branch at {position}")
            kinds[version] = paths[position]
        family = kinds[VERSIONS[0]] if len(set(kinds.values())) == 1 else "target_difference"
        counts[family]["bodies"] += 1
        if key in unmatched:
            row = unmatched[key]
            counts[family]["uncredited"] += 1
            counts[family].update([row["availability"], *row["outcomes"]])
            if row["outcomes"] == ["compiler_error"]:
                counts[family]["only_compiler_errors"] += 1
            counts[family]["trials"] += len(row["trials"])
        if family != "other":
            sites.append(dict(id=key, method=site["method"], paths=kinds, targets=site["targets"]))
    return dict(purpose="branch-triage-no-score", plan=pin, denominator=len(bodies), counts=counts, sites=sites)


def scan_payloads(plan, pin, compiler, asm, source, request=None):
    if digest(plan) != pin or file_hash(compiler) != plan["compiler"]:
        raise ValueError("Wrong compiler plan or JAR")
    if file_hash(asm) not in plan["classpath"][VERSIONS[-1]]["compiler"]:
        raise ValueError("Expected the pinned K2 compiler for ASM")
    tool = Path(__file__).with_name("compiler_oracles") / source
    result = subprocess.run(["java", "-cp", asm, tool, compiler], check=True, text=True,
                            input=request, stdout=subprocess.PIPE)
    return result.stdout.splitlines()


def inspect(plan, pin, compiler, asm):
    return branches(scan_payloads(plan, pin, compiler, asm, "BranchPaths.java"))


def default_asm():
    cp = json.loads((TOOLS / "build/inputs.json").read_bytes())[VERSIONS[-1]]["compiler"]
    asm, = (Path(f) for f in cp.split(os.pathsep) if Path(f).name.startswith("kotlin-compiler-embeddable-"))
    return asm


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--plan", type=Path, required=True)
    parser.add_argument("--plan-id", required=True)
    parser.add_argument("--compiler", type=Path, required=True, help="Original Reflekt plugin JAR")
    parser.add_argument("--asm", type=Path, help="Locally trusted kotlin-compiler-embeddable JAR")
    parser.add_argument("--gaps", type=Path, help="Optional output of compiler_survivors.py for this plan")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    plan = json.loads(args.plan.read_bytes())
    paths = inspect(plan, args.plan_id, args.compiler, args.asm or default_asm())
    result = classify(plan, paths, json.loads(args.gaps.read_bytes()) if args.gaps else None)
    with args.out.open("x") as stream:
        json.dump(result, stream, sort_keys=True, indent=2)
        stream.write("\n")
    print(json.dumps(result["counts"], indent=2))


if __name__ == "__main__":
    main()
