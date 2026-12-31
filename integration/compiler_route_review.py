"""Show which independently replayed witnesses a proposed hybrid schedule would omit."""
from argparse import ArgumentParser
from collections import defaultdict
from hashlib import sha256
import json
from pathlib import Path

from compiler_mutation.plan import VERSIONS, digest
from compiler_pilot_deltas import read_ledger, replay
from compiler_profile_grade import CHANGES, PUBLIC, STATUSES, check_coverage, suite_witness
from compiler_profile_inputs import PROFILE_NAMES
from compiler_profile_routes import route


def coverage_map(plan, ledger, profiles=PROFILE_NAMES):
    ids = plan["selected"]
    sites = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS) or not ids
            or sorted(sites) != ids or len(ids) != sum(s["scope"] == "body" for s in plan["sites"])):
        raise ValueError("Expected the complete paired body inventory")
    if [r["id"] for r in ledger] != ids:
        raise ValueError("Wrong or incomplete ordered ledger")
    hits = defaultdict(lambda: {v: [] for v in VERSIONS})
    for i, row in enumerate(ledger):
        check_coverage(row, sites[row["id"]], profiles)
        if row["slot"] != i or not row["observations"].keys() <= set(row["paired"]):
            raise ValueError("Unexpected slot or unpaired trial")
        for version, names in row["profiles"].items():
            for name in names:
                hits[name][version].append(i)
    return hits


def review(plan, ledgers, budget):
    # Use only the historical launcher's verdicts. The current fixture for a name may have changed.
    ids = plan["selected"]
    reach, outcomes = {}, defaultdict(set)
    witnesses = defaultdict(set)
    for ledger in ledgers:
        hits = coverage_map(plan, ledger)
        for row in ledger:
            key = row["id"]
            credit = row["credit"]
            if credit is not None:
                name = credit["profile"]
                trial = row["observations"].get(name, {})
                if trial.get("status") not in CHANGES:
                    raise ValueError("Missing replayed witness")
                keys = ({suite_witness(trial)} if name == "suite" else
                        (PUBLIC | {"application"}).intersection(trial["witnesses"]))
                if not credit["witness"] or credit["witness"] not in keys:
                    raise ValueError("Missing replayed witness")
                witnesses[key].add(name)
            for name, trial in row["observations"].items():
                if trial["status"] not in STATUSES:
                    raise ValueError("Unexpected trial status")
                result = trial["status"], credit is not None and credit["profile"] == name
                outcomes[key, name].add(result)
        for name, markers in hits.items():
            if reach.setdefault(name, markers) != markers:
                raise ValueError(f"Conflicting control coverage for {name}")
    profiles = sorted(reach, key=lambda p: (p == "suite", p))
    # Ask the production planner first. Witnesses play no part in its choices.
    rows = route(plan, reach, {}, profiles, shards=1, hybrid=budget)
    # A repaired observer can share its original name and hit map. Expose both results.
    mixed = [dict(id=k, profile=p, results=sorted(values))
             for (k, p), values in sorted(outcomes.items()) if len(values) > 1]
    displaced = []
    for row in rows:
        key, selected = row["id"], row["planned"]
        if key in witnesses and witnesses[key].isdisjoint(selected):
            statuses = {p: sorted({s for s, _ in outcomes.get((key, p), ())}) for p in selected}
            displaced.append(dict(id=key, source=row["source"], method=row["method"], operation=row["operation"],
                                  witnesses=sorted(witnesses[key]), planned=selected, observed=statuses))
    return dict(purpose="routing-review-no-score", plan=digest(plan), denominator=len(ids), hybrid=budget,
                profiles=profiles, witnessed_sites=len(witnesses), displaced=displaced, mixed=mixed)


def read_review(replay, pin, archives, budget):
    data = Path(replay).read_bytes()
    if sha256(data).hexdigest() != pin:
        raise ValueError("Replay report differs from its pin")
    report = json.loads(data)
    if report["purpose"] not in {"campaign-followup-no-score", "paired-pilot-deltas-no-score"}:
        raise ValueError("Expected independently replayed pilot deltas")
    plan = json.loads((archives[0] / "current-plan.json").read_bytes())
    if report["plan"] != digest(plan) or report["denominator"] != len(plan["selected"]):
        raise ValueError("Replay and compiler plan differ")
    if not report["pilots"]["before"] or not report["pilots"]["after"]:
        raise ValueError("Missing pilot group")
    pins = report["pilots"]["before"] + report["pilots"]["after"]
    ledgers = (read_ledger(folder, p["results"]) for folder, p in zip(archives, pins, strict=True))
    return dict(review(plan, ledgers, budget), replay=pin)


def read_campaign(checkout, archive, bundle, plan_id, results, summary, budget):
    plan = json.loads((Path(archive) / "current-plan.json").read_bytes())
    if digest(plan) != plan_id:
        raise ValueError("Campaign and compiler plan differ")
    ledger = replay(plan_id, checkout, archive, bundle, results, summary, campaign=True)
    return dict(review(plan, [ledger], budget), campaign=dict(bundle=bundle, results=results, summary=summary))


def main():
    parser = ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--replay", nargs=2, metavar=("REPORT", "SHA256"), help="Pinned pilot comparison")
    source.add_argument("--campaign", nargs=6, metavar=("CHECKOUT", "ARCHIVE", "BUNDLE", "PLAN", "RESULTS", "SUMMARY"),
                        help="Verify one full campaign using its original checkout and four independent pins")
    parser.add_argument("--archives", nargs="+", type=Path, help="All before then after archives for --replay")
    parser.add_argument("--hybrid", type=int, default=4)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if bool(args.archives) != bool(args.replay):
        parser.error("Use --archives only with --replay and supply both together")
    archives = args.archives or [Path(args.campaign[1])]
    if any(args.out.resolve().is_relative_to(p.resolve()) for p in archives):
        parser.error("Choose output outside the archives")
    result = (read_campaign(*args.campaign, args.hybrid) if args.campaign
              else read_review(*args.replay, archives, args.hybrid))
    with args.out.open("x") as stream:
        json.dump(result, stream, indent=2, sort_keys=True)
        stream.write("\n")
    print(f"{len(result['displaced'])} of {result['witnessed_sites']} sites omit all known detecting profiles, "
          f"{len(result['mixed'])} repeated site/profile pairs with mixed results")


if __name__ == "__main__":
    main()
