"""Identify K2 version guards and static helpers lacking a direct call path. This never changes the inventory."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
import json
from pathlib import Path

from compiler_branch_paths import default_asm, scan_payloads
from compiler_mutation.plan import VERSIONS, digest

KINDS = {"guarded", "guarded_callers", "guarded_receiver", "no_direct_caller", "open"}


def requests(plan):
    bodies = sorted((s for s in plan["sites"] if s["scope"] == "body"), key=lambda s: s["id"])
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS) or not bodies
            or [s["id"] for s in bodies] != plan["selected"] or len(set(plan["selected"])) != len(bodies)):
        raise ValueError("Expected the full paired body inventory")
    for site in bodies:
        for version in VERSIONS:
            fields = (version, site["owner"], site["method"], site["descriptor"],
                      site["targets"][version]["instruction"], site["opcode"])
            yield site, version, "\t".join(map(str, fields))


def coverage(plan, bundle, identifier):
    manifest = json.loads((bundle / "manifest.json").read_bytes())
    compiler = json.loads((bundle / "compiler/manifest.json").read_bytes())
    routes = json.loads((bundle / "routes.json").read_bytes())
    if (digest(manifest) != identifier or digest(compiler) != manifest["compiler"]
            or compiler["plan"] != digest(plan) or digest(routes) != manifest["routes"]
            or [r["id"] for r in routes] != plan["selected"]
            or any(set(r["profiles"]) != set(VERSIONS) for r in routes)):
        raise ValueError("Wrong pinned control selection")
    return {r["id"]: r["profiles"] for r in routes}


def classify(plan, lines, hits=None):
    flags = defaultdict(dict)
    answers = []
    for line in lines:
        if line.startswith("flag\t"):
            _, version, owner, name, value = line.split("\t")
            flag = flags[owner + "." + name]
            if version in flag or version not in VERSIONS or value not in ("0", "1"):
                raise ValueError("Invalid version flag")
            flag[version] = bool(int(value))
        else:
            answers.append(line.rsplit("\t", 1))
    if any(set(f) != set(VERSIONS) or len(set(f.values())) != 2 for f in flags.values()):
        raise ValueError("Incomplete or identical version flags")
    counts = {v: Counter() for v in VERSIONS}
    sites = {}
    for (site, v, expected), (position, kind) in zip(requests(plan), answers, strict=True):
        if position != expected or kind not in KINDS or kind.startswith("guarded") and not flags:
            raise ValueError("Wrong instruction or path classification")
        if kind == "open":
            continue
        key = site["id"]
        if hits is not None and hits[key][v]:
            raise ValueError(f"{key} reached on {v} contradicts {kind}")
        counts[v][kind] += 1
        sites.setdefault(key, dict(owner=site["owner"], method=site["method"], descriptor=site["descriptor"],
                                   operation=site["operation"], targets=site["targets"], paths={}))["paths"][v] = kind
    return dict(purpose="version-path-triage-no-score", plan=digest(plan), denominator=len(plan["selected"]),
                flags=flags, counts=counts, distinct=len(sites), sites=sites)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--plan", type=Path, required=True)
    parser.add_argument("--plan-id", required=True)
    parser.add_argument("--compiler", type=Path, required=True)
    parser.add_argument("--asm", type=Path, help="Locally trusted kotlin-compiler-embeddable JAR")
    parser.add_argument("--controls", nargs=2, metavar=("BUNDLE", "ID"), help="Cross-check the pinned coverage map")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    plan = json.loads(args.plan.read_bytes())
    hits = coverage(plan, Path(args.controls[0]), args.controls[1]) if args.controls else None
    request = "".join(row + "\n" for _, _, row in requests(plan))
    lines = scan_payloads(plan, args.plan_id, args.compiler, args.asm or default_asm(), "VersionPaths.java", request)
    result = classify(plan, lines, hits)
    result["controls"] = args.controls[1] if args.controls else None
    with args.out.open("x") as stream:
        json.dump(result, stream, sort_keys=True, indent=2)
        stream.write("\n")
    print(json.dumps({k: v for k, v in result.items() if k != "sites"}, indent=2))


if __name__ == "__main__":
    main()
