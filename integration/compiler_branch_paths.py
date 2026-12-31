"""Classify DevKit branch continuations for input design. No compiler execution or scoring."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
import json
import os
from pathlib import Path
import subprocess

from compiler_mutation.plan import TOOLS, VERSIONS, digest, file_hash
from compiler_profile_grade import NO_PAIR

BRANCHES = {"boolean-test", "zero-test", "null-test", "range-test", "identity-test"}
KINDS = {"target_throws", "fallthrough_throws", "both_throw", "same_destination", "iterator", "empty_shortcut", "other"}
THROWING = {"target_throws", "fallthrough_throws", "both_throw"}
CONTRACT_FILES = {"symbols/AdapterContract.kt", "symbols/InvokerContract.kt"}


def branches(lines):
    paths = {}
    for line in lines:
        version, owner, method, descriptor, index, opcode, kind = line.split("\t")
        key = version, owner, method, descriptor, int(index), int(opcode)
        if key in paths or kind not in KINDS:
            raise ValueError(f"Duplicate or invalid branch record {key}")
        paths[key] = kind
    return paths


def sensitivity(bodies, unmatched, branches):
    """Conditional ceilings on the full inventory. A throwing path or a contract check can still have a witness."""
    unpaired = {key for key, row in unmatched.items() if row["availability"] in NO_PAIR}
    exhausted = {key for key, row in unmatched.items() if row["availability"] == "exhausted"}
    throwing = {row["id"] for row in branches
                if row["id"] in unmatched and THROWING.intersection(row["paths"].values())}
    shortcuts = {row["id"] for row in branches
                 if row["id"] in unmatched and set(row["paths"].values()) == {"empty_shortcut"}}
    contracts = set()
    files = {}
    for path in sorted(CONTRACT_FILES):
        keys = {key for key in unmatched
                if all(bodies[key]["targets"][v]["path"].endswith("/" + path) for v in VERSIONS)}
        contracts.update(keys)
        files[path] = dict(uncredited=len(keys), unpaired=len(keys & unpaired),
                           trials=Counter(t for key in keys for t in unmatched[key]["trials"].values()),
                           artifacts=Counter(unmatched[key]["artifacts"] for key in keys))

    def ceiling(fixed):
        return dict(unconstrained=len(bodies) - len(fixed),
                    if_throwing_uncredited=len(bodies) - len(fixed | throwing),
                    if_contracts_uncredited=len(bodies) - len(fixed | contracts),
                    if_both_uncredited=len(bodies) - len(fixed | throwing | contracts))

    combined = throwing | contracts | shortcuts
    guards = dict(uncredited=len(shortcuts), unpaired=len(shortcuts & unpaired), exhausted=len(shortcuts & exhausted),
                  overlap=len(shortcuts & (throwing | contracts)),
                  artifacts=Counter(unmatched[key]["artifacts"] for key in shortcuts),
                  trials=Counter(t for key in shortcuts for t in unmatched[key]["trials"].values()),
                  frozen_with_contracts_and_throws=len(bodies) - len(combined | unpaired | exhausted),
                  retry_all_paired_with_contracts_and_throws=len(bodies) - len(combined | unpaired))
    return dict(contracts=files, throwing=len(throwing), overlap=len(throwing & contracts), empty_shortcuts=guards,
                frozen=ceiling(unpaired | exhausted), retry_all_paired=ceiling(unpaired))


def classify(plan, paths, gaps=None):
    """Match both instruction offsets. Preserve disagreement and keep every body in the plan."""
    pin = digest(plan)
    bodies = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS)
            or not bodies or sorted(bodies) != plan["selected"]
            or len(bodies) != sum(s["scope"] == "body" for s in plan["sites"])):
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
    result = dict(purpose="branch-triage-no-score", plan=pin, denominator=len(bodies), counts=counts, sites=sites)
    if gaps is not None:
        limits = sensitivity(bodies, unmatched, sites)
        if limits["frozen"]["unconstrained"] != gaps["frozen_ceiling"]:
            raise ValueError("Inconsistent frozen input ceiling")
        result["sensitivity"] = limits
    return result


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
    parser.add_argument("--gaps", type=Path, help="Add conditional ceilings using compiler_survivors.py output for this plan")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    plan = json.loads(args.plan.read_bytes())
    paths = inspect(plan, args.plan_id, args.compiler, args.asm or default_asm())
    result = classify(plan, paths, json.loads(args.gaps.read_bytes()) if args.gaps else None)
    with args.out.open("x") as stream:
        json.dump(result, stream, sort_keys=True, indent=2)
        stream.write("\n")
    print(json.dumps(result["counts"], indent=2))
    if "sensitivity" in result:
        print(json.dumps(result["sensitivity"], indent=2))


if __name__ == "__main__":
    main()
