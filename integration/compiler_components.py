"""Observe compiler contracts in isolation. These observations cannot earn application mutation credit."""
from argparse import ArgumentParser
from collections import Counter
import json
from pathlib import Path
from tempfile import TemporaryDirectory

from compiler_campaign import DEFAULT_TIMEOUT, build_plan, inputs
from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, TOOLS, VERSIONS, digest, file_hash
from compiler_mutation.runner import artifact
from compiler_profile_control import load
from compiler_profile_shards import exact_entries
from component_oracles import evidence as ev
from component_oracles import process, specification as spec

BLOCKING = {"unstable", "marker_sensitive", "wrong_marker", "different_by_version",
            "harness_error", "timeout", "unexpected_backend_change"}


def inputs_hashes():
    tools = Path(__file__).parent
    files = [Path(__file__), *(tools / ("compiler_profile_" + name + ".py") for name in ("control", "evidence", "shards")),
             *(p for p in process.HERE.iterdir() if p.suffix in (".kt", ".java", ".py"))]
    return {f.resolve().relative_to(ROOT).as_posix(): file_hash(f) for f in files}


def inspect_profile(work, out, cp, plan, options, rows, expected, run):
    name = rows[0]["profile"]
    count = len(plan["selected"])
    controls = {v: {} for v in VERSIONS}
    backend = {}

    def trial(version, row, role):
        target = row["id"] if role in ev.MUTANTS else "original"
        folder = out / name / version / target / role
        args, stamp = process.command(work, version, cp[version], row, role, folder, options["positive"])
        if run:
            previous = work / version / "previous" if name == "scope" else None
            process.execute(folder, args, stamp, options["timeout"], previous)
        result = process.read(folder, stamp, row, role, count, backend.get(version), expected)
        if role == "backend" and name == "shared":
            process.check_backend(work, version, cp[version], folder / "classes.zip")
        return result

    for v in VERSIONS:
        if name in spec.TYPED:
            backend[v] = trial(v, rows[0], "backend")
        for role in ("control", "coverage"):
            observed = trial(v, rows[0], role)
            ev.require(observed["status"] == "ok", f"Failed {name}/{v}/{role} under {out}: {observed}")
            if role == "control":
                ev.require(not observed["markers"], f"Unexpected instrumentation in {v}/{role}")
            mismatches = [k for k in expected if expected[k] != observed["values"][k]]
            if mismatches:
                k = mismatches[0]
                raise ValueError(f"{name}/{v}/{role} disagrees with {k} in {out}: "
                                 f"expected {expected[k]!r}, got {observed['values'][k]!r}")
            controls[v][role] = observed
    evidence = {}
    attempted = set()
    markers = {v: set(controls[v]["coverage"]["markers"]) for v in VERSIONS}
    if run:
        paired = set.intersection(*markers.values())
        print(name, "paired sites", sum(row["slot"] in paired for row in rows), "of", len(rows), flush=True)
    for row in rows:
        key, slot = row["id"], row["slot"]
        reached = [v for v in VERSIONS if slot in markers[v]]
        result = {"status": "not_observed" if len(reached) != len(VERSIONS) else "map_only"}
        if not options["map_only"] and len(reached) == len(VERSIONS):
            attempts = {v: {label: trial(v, row, label) for label in ev.MUTANTS} for v in VERSIONS}
            result = ev.classify(attempts, slot, expected, covered=True)
            result["trials"] = {v: {role: {k: val for k, val in obs.items() if k != "values"}
                                     for role, obs in data.items()} for v, data in attempts.items()}
            attempted.add(key)
            if run:
                print(name, key, result["status"], flush=True)
        evidence[key] = dict(result, reached=reached)
    for v in VERSIONS:
        controls[v]["restored"] = trial(v, rows[0], "restored")
        ev.baseline(controls[v], expected)
        base = out / name / v
        exact_entries(base, attempted | {"original"})
        exact_entries(base / "original", set(ev.CONTROLS) | ({"backend"} if v in backend else set()))
        for key in attempted:
            exact_entries(base / key, ev.MUTANTS)
    exact_entries(out / name, VERSIONS)
    return dict(backend=backend, sites=evidence, outcomes=dict(Counter(r["status"] for r in evidence.values())))


def report(manifest, observations, raw):
    sites, observations_by_kind, blocked = {}, {}, {}
    for name, result in observations.items():
        for key, row in result["sites"].items():
            if key in sites or manifest["selection"][key]["profile"] != name:
                raise ValueError(f"Duplicated or misplaced component observation {key}")
            sites[key] = row["status"]
            kind = manifest["selection"][key]["evidence"]
            observations_by_kind.setdefault(kind, Counter())[row["status"]] += 1
            states = {item["status"] for group in row.get("trials", {}).values() for item in group.values()}
            failures = sorted((states | {row["status"]}) & BLOCKING)
            if failures:
                blocked[key] = failures
    if sites.keys() != manifest["selection"].keys():
        raise ValueError("Incomplete component observations")
    return dict(purpose=manifest["purpose"], request=digest(manifest), raw=raw, selected=len(sites),
                evidence=observations_by_kind, blocked=blocked, profiles=observations)


def run_or_verify(args, work):
    out = args.out.resolve()
    run = args.action == "run"
    if run:
        options = dict(profiles=args.profiles, sites=args.sites, map_only=args.map_only, positive=args.positive,
                       timeout=args.timeout)
    else:
        exact_entries(out, ("request.json", "report.json", "observations"))
        stored = load(out / "report.json")
        ev.same(digest(stored), args.report_id, "Trusted report ID and saved report")
        request = load(out / "request.json")
        ev.same(digest(request), stored["request"], "Saved request")
        options = request["options"]
    paths, compiler = inputs(args.inputs)
    jar = args.jar.resolve()
    plan = build_plan(jar, paths, compiler, work, "full", timeout=options["timeout"])
    rows = spec.select(plan, options["profiles"], options["sites"], options["positive"])
    profiles = {row["profile"] for row in rows.values()}
    generated = process.prepare(plan, jar, paths, compiler, work, rows, profiles, options)
    answers = {name: spec.answers(name, options["positive"]) for name in profiles}
    manifest = dict(schema=1, purpose="compiler-components-no-score", versions=list(VERSIONS), options=options,
                    compiler=plan["compiler"], inventory=digest(plan), inventory_size=len(plan["selected"]),
                    selection=rows, answers=answers,
                    inputs=inputs_hashes(), payload=generated)
    if run:
        out.mkdir(parents=True)
        save(out / "request.json", manifest)
    else:
        ev.same(manifest, request, "Compiler, host, probes, source files or selected inputs")
    folder = out / "observations"
    observations = {name: inspect_profile(work, folder, paths, plan, options,
                                          [row for row in rows.values() if row["profile"] == name], answers[name], run)
                    for name in sorted(profiles)}
    exact_entries(folder, profiles)
    result = report(manifest, observations, artifact(folder))
    if run:
        save(out / "report.json", result)
    else:
        ev.same(result, stored, "Replayed component evidence")
    print(json.dumps({key: value for key, value in result.items() if key != "profiles"}, indent=2))
    print(digest(result))
    return int(bool(result["blocked"]))


def main():
    parser = ArgumentParser(description=__doc__)
    common = ArgumentParser(add_help=False)
    common.add_argument("--jar", type=Path, required=True)
    common.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    common.add_argument("--out", type=Path, required=True)
    actions = parser.add_subparsers(dest="action", required=True)
    run = actions.add_parser("run", parents=[common])
    run.add_argument("--map-only", action="store_true", help="Run clean and instrumented controls on both K2 targets")
    run.add_argument("--positive", action="store_true", help="Separately test fusible calls, declared companions or partitions with properties")
    run.add_argument("--timeout", type=int, default=DEFAULT_TIMEOUT)
    group = run.add_mutually_exclusive_group()
    group.add_argument("--profiles", nargs="+", choices=("fast", "typed", *spec.ANSWERS),
                       help="Default fast runs the model checks. Use empty for boundary cases.")
    group.add_argument("--sites", nargs="+", help="Distinct body IDs from the current inventory")
    verify = actions.add_parser("verify", parents=[common])
    verify.add_argument("--report-id", required=True, help="Final ID printed by run")
    args = parser.parse_args()
    with TemporaryDirectory(prefix="reflekt-components-") as work:
        return run_or_verify(args, Path(work))


if __name__ == "__main__":
    raise SystemExit(main())
