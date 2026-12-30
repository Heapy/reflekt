"""Replay alternate inputs. An explicit hybrid plan scores only current, independently confirmed changes."""
from argparse import ArgumentParser
from collections import Counter
import json
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory

import compiler_profile_suite as suite
from compiler_campaign import part_folder
from compiler_mutation.evidence import GATE_HELP, save
from compiler_mutation.plan import TOOLS, VERSIONS, digest, write_source_tables
from compiler_mutation.runner import artifact
from compiler_profile_control import equal, graded, load, pack, payload, restore
from compiler_profile_grade import BLOCKING, STATUSES, availability, current, executed, witness
from compiler_profile_evidence import decide, record, replay
from compiler_profile_routes import summarize


def exact_entries(folder, names):
    if {p.name for p in folder.iterdir()} != set(names):
        raise ValueError(f"Unexpected or missing trial entries in {folder}")


def replay_jobs(folder, rows, before, controls, invoke=None, *, hybrid=False):
    results = {}
    for row in rows:
        key = row["id"]
        if not row["planned"]:
            continue
        results[key] = {}
        for profile in row["planned"]:
            base = folder / key / profile

            multi = profile == "suite"

            def phase(role, scenario=None):
                observations = {}
                for v in VERSIONS:
                    target = base / v / role
                    if invoke:
                        if multi:
                            invoke(role, row, profile, v, target, scenario)
                        else:
                            invoke(role, row, profile, v, target)
                    if not target.is_dir():
                        raise ValueError(f"Missing trial {target}")
                    if multi:
                        observations[v] = suite.read(target, role, row["slot"])
                        continue
                    check = (row["slot"], before[profile][v][1]) if hybrid else None
                    observations[v] = replay(target, profile, role, controls / v, checked=check)
                return observations

            marked = phase("marked")
            decide_pair = suite.decide if multi else decide
            result = decide_pair(before[profile], row["slot"], marked)
            roles = ["marked"]
            if result["status"] == "repeat":
                plain = phase("plain", result.get("scenario"))
                result = decide_pair(before[profile], row["slot"], marked, plain)
                roles.append("plain")
            exact_entries(base, VERSIONS)
            for v in VERSIONS:
                exact_entries(base / v, roles)
            results[key][profile] = result
            if invoke:
                print(row["slot"], key, profile, result["status"], flush=True)
            if hybrid and witness(profile, result):
                break
        exact_entries(folder / key, results[key])
    exact_entries(folder, results)
    return results


def aggregate(table, parts, *, hybrid=False):
    expected = {r["shard"] for r in table if r["planned"]}
    if expected != set(range(len(parts))):
        raise ValueError("Missing or repeated profile shards")
    for number, part in enumerate(parts):
        if set(part) != {r["id"] for r in table if r["shard"] == number}:
            raise ValueError(f"Missing or unexpected ID in profile shard {number}")
    outcomes = {}
    for row in table:
        key = row["id"]
        result = parts[row["shard"]][key] if row["planned"] else {}
        if hybrid:
            executed(row, result)
        elif set(result) != set(row["planned"]) or any(item["status"] not in STATUSES for item in result.values()):
            raise ValueError(f"Unplanned profile result for {key}")
        outcomes[key] = result
    return outcomes


def run_cases(plan, subset, jar, compiler, work, paths, controls):
    patch = payload(plan, jar, compiler, work, {row["slot"] for row in subset})
    owners = {site["id"]: site["owner"] for site in plan["sites"]}
    prepared = {}

    def invoke(role, row, profile, version, folder, scenario=None):
        # A site can reach many profiles. Materialize each variant only once per site and K2 target.
        variant = work / f"{version}-{role}.jar"
        if prepared.get(variant) != row["id"]:
            patch.write(version, variant, row["slot"], owners[row["id"]], role)
            prepared[variant] = row["id"]
        if profile == "suite":
            suite.record(paths[version], version, controls, work, folder, variant, scenario)
        else:
            record(paths[version], folder, profile, variant, controls / version)

    return invoke


def report(out, bundle, identifier, plan, table, previous, results, *, gate=False):
    summary = summarize(table, previous)
    observed = Counter()
    for profiles in results.values():
        observed.update(item["status"] for item in profiles.values())
    request = load(bundle / "manifest.json")
    skipped = 0
    unreachable = False
    options = request["options"]
    if graded(options):
        pilot = options["max_sites"] is not None or "pilot_sites" in options or "pilot" in options
        grade = current(plan, table, results, request["profiles"], pilot=pilot)
        summary["current_score"] = grade
        skipped = grade["skipped_after_proof"]
        if "pilot" in options:
            # Even a high upper bound proves no minimum score. Only a full run can pass the gate.
            possible = grade["possible_with_remaining_inputs"]
            unreachable = possible < grade["minimum"]
            summary["ceiling_pilot"] = dict(max_marked_per_version=options["pilot"],
                                            minimum_verdict="unreachable" if unreachable else "inconclusive",
                                            target_verdict="unreachable" if possible < grade["target"] else "inconclusive")
    if observed.total() + skipped != summary["planned_pairs"]:
        raise ValueError("An assigned trial has no outcome")
    # Keep the exact original selection and results, including IDs absent in the current revision.
    if request["original"] is not None:
        shutil.copytree(bundle / "original", out / "original", dirs_exist_ok=True)
    elif previous or (bundle / "original").exists() or (out / "original").exists():
        raise ValueError("Unexpected historical census in a fresh run")
    shutil.copytree(bundle / "controls", out / "controls", dirs_exist_ok=True)
    for name in ("manifest.json", "observability.json", "observability.tsv", "routes.json", "budget.json"):
        shutil.copyfile(bundle / name, out / name)
    save(out / "current-plan.json", plan)
    write_source_tables(out, plan)
    ledger = []
    for row in table:
        observations = results[row["id"]]
        entry = dict(row, observations=observations)
        if "current_score" in summary:
            proof = executed(row, observations)
            entry["credit"] = dict(profile=proof[0], witness=proof[1]) if proof else None
            entry["availability"] = availability(row, observations, proof)
        ledger.append(entry)
    save(out / "profile-results.json", ledger)
    summary.update(purpose=request["purpose"], bundle=identifier, current_plan=digest(plan),
                   trials=dict(observed), difference_sites={
                       status: sum(any(t["status"] == status for t in items.values()) for items in results.values())
                       for status in ("value_change", "diagnostic_change")})
    save(out / "summary.json", summary)
    print(json.dumps({k: v for k, v in summary.items() if k not in ("new", "removed", "marked_by_shard")}, indent=2))
    return int(unreachable or any(observed[key] for key in BLOCKING) or (gate and not summary["current_score"]["passed"]))


def dispatch(args, work):
    bundle = args.bundle.resolve()
    if args.action == "pack":
        print(pack(args, bundle, work))
        return 0
    out = args.out.resolve()
    if out.is_relative_to(bundle) or bundle.is_relative_to(out):
        raise ValueError("Keep the control bundle separate from results")
    plan, table, before, previous, paths, compiler, jar, count = restore(bundle, args.id, work)
    hybrid = graded(load(bundle / "manifest.json")["options"])
    gate = args.action == "merge" and args.gate
    if gate and not hybrid:
        raise ValueError("A current gate requires a frozen hybrid selection")
    controls = bundle / "controls"
    out.mkdir(parents=True, exist_ok=True)
    worker = args.action == "run"
    if worker:
        if not 0 <= args.shard < count:
            raise ValueError("Unplanned profile shard")
    elif set(out.glob("part-*")) != {part_folder(out, i, count) for i in range(count)}:
        raise ValueError("Missing or foreign profile shards")
    parts = []
    for i in ([args.shard] if worker else range(count)):
        subset = [row for row in table if row["shard"] == i]
        folder = part_folder(out, i, count)
        raw = folder / "attempts"
        launch = None
        if worker:
            folder.mkdir()
            launch = run_cases(plan, subset, jar, compiler, work, paths, controls)
        else:
            exact_entries(folder, {"attempts", "part.json"})
        results = replay_jobs(raw, subset, before, controls, launch, hybrid=hybrid)
        part = dict(id=args.id, index=i, count=count, results=results, evidence=artifact(raw))
        if worker:
            save(folder / "part.json", part)
            return 0
        equal(part, load(folder / "part.json"), f"replayed results for worker {i}")
        parts.append(results)
    joined = aggregate(table, parts, hybrid=hybrid)
    return report(out, bundle, args.id, plan, table, previous, joined, gate=gate)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, required=True)
    actions = parser.add_subparsers(dest="action", required=True)
    planner = actions.add_parser("pack", allow_abbrev=False)
    planner.add_argument("--jar", type=Path, required=True)
    planner.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    planner.add_argument("--adapters", type=Path, default=TOOLS / "build/adapters.json")
    planner.add_argument("--js-inputs", type=Path, default=TOOLS / "build/js.json")
    origin = planner.add_mutually_exclusive_group(required=True)
    origin.add_argument("--fresh", action="store_true", help="Run without historical evidence or priority")
    origin.add_argument("--source", type=Path, help="Previous full census output")
    planner.add_argument("--plan-id", help="Trusted original plan digest")
    planner.add_argument("--results-sha", help="SHA-256 of original results.json")
    planner.add_argument("--summary-sha", help="SHA-256 of original summary.json")
    planner.add_argument("--profiles", nargs="+", required=True,
                         help="Profile names, jvm for all focused JVM inputs, suite for the multi-probe program")
    planner.add_argument("--shards", type=int, required=True)
    pilot = planner.add_mutually_exclusive_group()
    pilot.add_argument("--max-sites", type=int, help="Pilot only. Defer remaining sites, preserving all rows")
    pilot.add_argument("--pilot-sites", nargs="+", help="Pilot only. Exercise these paired IDs on this compiler")
    budget = planner.add_mutually_exclusive_group()
    budget.add_argument("--per-site", type=int, help="Pilot only. Cap paired profiles per site")
    budget.add_argument("--pilot", type=int, metavar="N",
                        help="Pilot all pairs on sites requiring at most N marked K2 invocations per version")
    budget.add_argument("--hybrid", type=int, metavar="N",
                        help="Grade the current compiler with up to N relevant profiles per body")
    worker = actions.add_parser("run")
    worker.add_argument("--shard", type=int, required=True)
    combine = actions.add_parser("merge")
    combine.add_argument("--gate", action="store_true", help=GATE_HELP)
    for action in (worker, combine):
        action.add_argument("--id", required=True)
        action.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.action == "pack":
        pins = args.plan_id, args.results_sha, args.summary_sha
        if args.fresh and any(pin is not None for pin in pins):
            planner.error("--fresh cannot use archived census pins")
        if not args.fresh and not all(pins):
            planner.error("--source requires --plan-id, --results-sha and --summary-sha")
        if args.pilot is not None and (args.max_sites is not None or args.pilot_sites is not None):
            planner.error("--pilot cannot be combined with --max-sites or --pilot-sites")
    with TemporaryDirectory(prefix="compiler-profiles-") as directory:
        return dispatch(args, Path(directory))


if __name__ == "__main__":
    raise SystemExit(main())
