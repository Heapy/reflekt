"""Audit alternate inputs for a complete compiler population without assigning any new gate points."""
from argparse import ArgumentParser
from collections import Counter
import json
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory

from compiler_campaign import part_folder
from compiler_mutation.evidence import save
from compiler_mutation.plan import TOOLS, VERSIONS, digest
from compiler_mutation.runner import artifact
from compiler_profile_control import equal, load, pack, payload, restore
from compiler_profile_evidence import decide, record, replay
from compiler_profile_routes import summarize


STATUSES = {"value_change", "diagnostic_change", "survived", "version_disagreement", "compiler_error",
            "application_error", "report_error", "timed_out", "harness_error", "unstable"}


def exact_entries(folder, names):
    if {p.name for p in folder.iterdir()} != set(names):
        raise ValueError(f"Unexpected or missing trial entries in {folder}")


def replay_jobs(folder, rows, before, controls, invoke=None):
    results = {}
    for row in rows:
        key = row["id"]
        if not row["planned"]:
            continue
        results[key] = {}
        for profile in row["planned"]:
            base = folder / key / profile

            def phase(role):
                observations = {}
                for v in VERSIONS:
                    target = base / v / role
                    if invoke:
                        invoke(role, row, profile, v, target)
                    if not target.is_dir():
                        raise ValueError(f"Missing trial {target}")
                    observations[v] = replay(target, profile, role, controls / v)
                return observations

            marked = phase("marked")
            result = decide(before[profile], row["slot"], marked)
            roles = ["marked"]
            if result["status"] == "repeat":
                result = decide(before[profile], row["slot"], marked, phase("plain"))
                roles.append("plain")
            exact_entries(base, VERSIONS)
            for v in VERSIONS:
                exact_entries(base / v, roles)
            results[key][profile] = result
            if invoke:
                print(row["slot"], key, profile, result["status"], flush=True)
        exact_entries(folder / key, row["planned"])
    exact_entries(folder, results)
    return results


def aggregate(table, parts):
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
        if set(result) != set(row["planned"]) or any(item["status"] not in STATUSES for item in result.values()):
            raise ValueError(f"Unplanned profile result for {key}")
        outcomes[key] = result
    return outcomes


def run_cases(plan, subset, jar, compiler, work, paths, controls):
    patch = payload(plan, jar, compiler, work, {row["slot"] for row in subset})
    owners = {site["id"]: site["owner"] for site in plan["sites"]}
    prepared = {}

    def invoke(role, row, profile, version, folder):
        # A site can reach many profiles. Materialize each variant only once per site and K2 target.
        variant = work / f"{version}-{role}.jar"
        if prepared.get(variant) != row["id"]:
            patch.write(version, variant, row["slot"], owners[row["id"]], role)
            prepared[variant] = row["id"]
        record(paths[version], folder, profile, variant, controls / version)

    return invoke


def report(out, bundle, identifier, plan, table, previous, results):
    summary = summarize(table, previous)
    observed = Counter()
    for profiles in results.values():
        observed.update(item["status"] for item in profiles.values())
    if observed.total() != summary["planned_pairs"]:
        raise ValueError("An assigned trial has no outcome")
    # Keep the exact original selection and results, including IDs absent in the current revision.
    shutil.copytree(bundle / "original", out / "original", dirs_exist_ok=True)
    shutil.copytree(bundle / "controls", out / "controls", dirs_exist_ok=True)
    for name in ("manifest.json", "observability.json", "observability.tsv", "routes.json", "budget.json"):
        shutil.copyfile(bundle / name, out / name)
    save(out / "current-plan.json", plan)
    save(out / "profile-results.json", [dict(**row, observations=results[row["id"]]) for row in table])
    summary.update(purpose="alternatives-no-score", bundle=identifier, current_plan=digest(plan),
                   trials=dict(observed), difference_sites={
                       status: sum(any(t["status"] == status for t in items.values()) for items in results.values())
                       for status in ("value_change", "diagnostic_change")})
    save(out / "summary.json", summary)
    print(json.dumps({k: v for k, v in summary.items() if k not in ("new", "removed", "marked_by_shard")}, indent=2))
    return int(bool(observed["unstable"] or observed["harness_error"] or observed["timed_out"]))


def dispatch(args, work):
    bundle = args.bundle.resolve()
    if args.action == "pack":
        print(pack(args, bundle, work))
        return 0
    out = args.out.resolve()
    if out.is_relative_to(bundle) or bundle.is_relative_to(out):
        raise ValueError("Keep the control bundle separate from results")
    plan, table, before, previous, paths, compiler, jar, count = restore(bundle, args.id, work)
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
        results = replay_jobs(raw, subset, before, controls, launch)
        part = dict(id=args.id, index=i, count=count, results=results, evidence=artifact(raw))
        if worker:
            save(folder / "part.json", part)
            return 0
        equal(part, load(folder / "part.json"), f"replayed results for worker {i}")
        parts.append(results)
    return report(out, bundle, args.id, plan, table, previous, aggregate(table, parts))


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, required=True)
    actions = parser.add_subparsers(dest="action", required=True)
    planner = actions.add_parser("pack")
    planner.add_argument("--jar", type=Path, required=True)
    planner.add_argument("--inputs", type=Path, default=TOOLS / "build/inputs.json")
    planner.add_argument("--adapters", type=Path, default=TOOLS / "build/adapters.json")
    planner.add_argument("--js-inputs", type=Path, default=TOOLS / "build/js.json")
    planner.add_argument("--source", type=Path, required=True, help="Previous full census output")
    planner.add_argument("--plan-id", required=True, help="Trusted original plan digest")
    planner.add_argument("--results-sha", required=True, help="SHA-256 of original results.json")
    planner.add_argument("--summary-sha", required=True, help="SHA-256 of original summary.json")
    planner.add_argument("--profiles", nargs="+", required=True, help="Profile names in priority order")
    planner.add_argument("--shards", type=int, required=True)
    planner.add_argument("--max-sites", type=int, help="Pilot only. Defer remaining sites, preserving all rows")
    planner.add_argument("--per-site", type=int, help="Pilot only. Cap paired profiles per site")
    worker = actions.add_parser("run")
    worker.add_argument("--shard", type=int, required=True)
    combine = actions.add_parser("merge")
    for action in (worker, combine):
        action.add_argument("--id", required=True)
        action.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    with TemporaryDirectory(prefix="compiler-profiles-") as directory:
        return dispatch(args, Path(directory))


if __name__ == "__main__":
    raise SystemExit(main())
