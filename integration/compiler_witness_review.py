"""Check a full hybrid dispatch against all pinned historical detectors. Advisory only."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
import json
from pathlib import Path

from compiler_branch_paths import default_asm
from compiler_control_review import load_dispatch, scheduled_witnesses
from compiler_cross_plan import read_campaign
from compiler_incremental_score import classify, evidence, load_inventory
from compiler_mutation.plan import digest
from compiler_pilot_deltas import replay


def history(spec, asm):
    archive, jar, report, pin = spec
    plan = Path(archive) / "current-plan.json"
    plan_id, rows = read_campaign(plan, archive, report, pin)
    return load_inventory((plan, jar, plan_id), asm), rows.values(), pin


def previous(head, histories):
    """Match every historical method to the head directly, even if a revision in between changed it."""
    sources, positions = {}, defaultdict(list)
    for base, rows, pin in histories:
        key = digest(base[0])
        if key in sources:
            raise ValueError("Supply one combined replay per historical plan")
        _, matches, _ = classify(base, head)
        witnesses = {row["id"]: sorted(row["witnesses"]) for row in rows if row["witnesses"]}
        count = 0
        for current, old in matches.items():
            if old in witnesses:
                positions[current].append(dict(plan=key, id=old, profiles=witnesses[old]))
                count += 1
        sources[key] = dict(replay=pin, unchanged=len(matches), with_witness=count)
    return sources, [
        dict(head=site, base=sorted(origins, key=lambda row: row["plan"]),
             previous=sorted({p for row in origins for p in row["profiles"]}))
        for site, origins in sorted(positions.items())
    ]


def review(head, histories, dispatch, ledger=None):
    profiles, routes = dispatch
    sources, checks = previous(head, histories)
    if [r["id"] for r in routes] != head[0]["selected"]:
        raise ValueError("Incomplete dispatch or different head inventory")
    schedule = scheduled_witnesses(checks, routes)
    result = dict(purpose="historical-witness-review-no-score", head=digest(head[0]),
                  denominator=len(routes), sources=sources, tracked=len(checks), schedule=schedule)
    if ledger is None:
        return result

    # Compare only the independently merged campaign. Earlier pilots are leads, never head evidence.
    _, trials, credited, _ = evidence(head[0], [(profiles, ledger)])
    for route, row in zip(routes, ledger, strict=True):
        if any(row.get(k) != v for k, v in route.items()) or not row["observations"].keys() <= set(route["planned"]):
            raise ValueError("Merged trials differ from the verified schedule")
    counts, outstanding = Counter(), []
    for check in checks:
        key = check["head"]
        known = set(check["previous"])
        if credited[key]:
            counts["same_profile" if known & credited[key] else "different_profile"] += 1
            continue
        tested = set(trials[key])
        repeated = known & tested
        outcomes = {p: sorted(s.status for s in attempts) for p, attempts in sorted(trials[key].items())}
        if not repeated:
            state = "not_retried"
        elif repeated != known:
            state = "partial_repeat"
        elif all(outcomes[p] == ["survived"] for p in known):
            state = "survived"
        else:
            state = "unconfirmed"
        counts[state] += 1
        outstanding.append(dict(**check, state=state, trials=outcomes, untried=sorted(known - tested)))
    return dict(result, comparisons=counts, outstanding=outstanding)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--history", nargs=4, action="append", required=True,
                        metavar=("ARCHIVE", "PLUGIN", "REPLAY", "REPLAY_SHA256"),
                        help="Repeat per previous campaign with its independently replayed survivor or follow-up report")
    parser.add_argument("--controls", nargs=4, required=True, metavar=("CHECKOUT", "BUNDLE", "BUNDLE_ID", "PLAN_ID"))
    parser.add_argument("--results", nargs=3, metavar=("ARCHIVE", "RESULTS_SHA256", "SUMMARY_SHA256"),
                        help="Additionally replay the merged results from this same full dispatch")
    parser.add_argument("--asm", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    checkout, folder, bundle, plan_id = args.controls
    inputs = [folder, *(spec[0] for spec in args.history)]
    if args.results:
        inputs.append(args.results[0])
    if any(args.out.resolve().is_relative_to(Path(p).resolve()) for p in inputs):
        parser.error("Choose output outside the archives")
    asm = args.asm or default_asm()
    dispatch = load_dispatch(plan_id, checkout, folder, bundle)
    compiler = Path(folder) / "compiler"
    head = load_inventory((compiler / "plan.json", compiler / "compiler.jar", plan_id), asm)
    ledger = None
    if args.results:
        archive, results, summary = args.results
        ledger = replay(plan_id, checkout, archive, bundle, results, summary, campaign=True)
    result = review(head, (history(spec, asm) for spec in args.history), dispatch, ledger)
    result["controls"] = bundle
    if args.results:
        result["results"] = dict(ledger=results, summary=summary)
    with args.out.open("x") as stream:
        json.dump(result, stream, sort_keys=True, indent=2)
        stream.write("\n")
    print(json.dumps(dict(tracked=result["tracked"], schedule=result["schedule"]["counts"],
                          comparisons=result.get("comparisons")), indent=2))


if __name__ == "__main__":
    main()
