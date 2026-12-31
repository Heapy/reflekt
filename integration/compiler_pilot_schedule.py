"""Preview the current JVM schedule using verified pilot coverage on one frozen compiler. No score."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
import json
from pathlib import Path
from typing import NamedTuple

from compiler_incremental_score import observation
from compiler_mutation.plan import digest
from compiler_pilot_deltas import archived_replay, fixture_signatures, require_current_fixtures
from compiler_profile_grade import BLOCKING, NO_PAIR
from compiler_profile_inputs import PROFILE_NAMES
from compiler_profile_routes import route
from compiler_route_review import coverage_map


class Run(NamedTuple):
    plan: dict
    signatures: dict
    rows: list
    options: dict


def load(spec, *, campaign=False):
    checkout, folder, bundle, plan_id, results, summary = spec
    rows, signatures = archived_replay(plan_id, checkout, folder, bundle, results, summary,
                                       campaign=campaign, fixtures=True)
    manifest = json.loads((Path(folder) / "manifest.json").read_bytes())
    plan = json.loads((Path(folder) / "current-plan.json").read_bytes())
    if (digest(manifest) != bundle or digest(plan) != plan_id or manifest["original"] is not None
            or set(signatures) != set(manifest["profiles"]) or "js" in signatures):
        raise ValueError("Expected a pinned fresh JVM replay")
    if not campaign:
        require_current_fixtures(signatures)
    return Run(plan, signatures, rows, manifest["options"])


def inventory(plan):
    # Hosts and adapter classpaths can differ. The compiler, sources and every mutation must match.
    return {key: value for key, value in plan.items() if key not in {"execution", "classpath"}}


def controls(run):
    reach = coverage_map(run.plan, run.rows, run.signatures.keys())
    if reach.keys() != run.signatures.keys():
        raise ValueError("Missing pilot coverage map")
    return reach


def reopened_inputs(old, row, changed, updated, active):
    """Find new trials for exhausted or unpaired sites. A refreshed miss replaces both old hits."""
    previous = old["availability"]
    if previous != "exhausted" and previous not in NO_PAIR:
        return None
    ready = set(row["paired"]).intersection(updated) - active.keys()
    new = ready.difference(old["paired"])
    edited = ready.intersection(changed, old["paired"])
    if not new and not edited:
        return None
    return dict(id=old["id"], slot=old["slot"], source=old["source"], method=old["method"],
                operation=old["operation"], previous=previous, newly_paired=sorted(new), edited=sorted(edited),
                scheduled=[p for p in row["planned"] if p in new or p in edited])


def scheduled_candidates(old, row, active, changed, stale):
    """Partition scheduled trials on unwitnessed sites by what the archive already tested."""
    for profile in row["planned"]:
        if profile in active or profile in stale:
            continue
        previous = old["observations"].get(profile)
        if previous is not None:
            if profile not in changed:
                continue
            reason = "edited_retry"
        else:
            reason = "first_trial" if profile in old["paired"] else "new_pair"
        yield profile, dict(id=old["id"], slot=old["slot"], source=old["source"], method=old["method"],
                            operation=old["operation"], reason=reason, previous=previous["status"] if previous else None)


def preview(base, pilots):
    reach = controls(base)
    current = fixture_signatures(base.signatures)
    changed = {p for p, signature in base.signatures.items() if signature != current[p]}
    updated = {}
    repeats = defaultdict(lambda: defaultdict(set))
    blockers = []
    outcomes = Counter()
    for index, pilot in enumerate(pilots, 1):
        if inventory(pilot.plan) != inventory(base.plan):
            raise ValueError("Different compiler or mutation inventory")
        for profile, hits in controls(pilot).items():
            if profile in updated and updated[profile] != hits:
                raise ValueError(f"Conflicting paired or one-sided controls for {profile}")
            updated[profile] = hits
        for row in pilot.rows:
            for profile, trial in row["observations"].items():
                outcomes[trial["status"]] += 1
                if trial["status"] in BLOCKING:
                    blockers.append(dict(evidence_index=index, id=row["id"], profile=profile, trial=trial))
                repeats[row["id"]][profile].add(observation(profile, trial, row["credit"]))

    # Replace the entire control map, including misses. Never combine one-sided hits or
    # choose a profile based on its results. Only compare witnesses after planning.
    reach.update(updated)
    order = sorted(reach.keys() - {"suite"}) + (["suite"] if "suite" in reach else [])
    budget = base.options["hybrid"]
    if type(budget) is not int or budget < 1:
        raise ValueError("Expected a full hybrid campaign")
    table = route(base.plan, reach, {}, order, shards=base.options["shards"], hybrid=budget)
    planned = {row["id"]: row["planned"] for row in table}
    for failure in blockers:
        failure["scheduled"] = failure["profile"] in planned[failure["id"]]
    history, leads, conflicts = [], [], []
    reopened = []
    candidates = defaultdict(list)
    stale = changed - updated.keys()
    counts = Counter(displaced=0, unconfirmed=0, without_alternative=0, unscheduled_leads=0)
    pending = defaultdict(list)
    for old, row in zip(base.rows, table, strict=True):
        key = row["id"]
        active = repeats.get(key, {})
        confirmed = set()
        for name, samples in sorted(active.items()):
            if len(samples) > 1:
                conflicts.append(dict(id=key, profile=name, statuses=sorted(s.status for s in samples)))
            elif next(iter(samples)).key:
                confirmed.add(name)
        selected = sorted(confirmed.intersection(row["planned"]))
        if old["credit"]:
            original = old["credit"]["profile"]
            scheduled = original in row["planned"]
            if original in changed and original not in active:
                pending[original].append(key)
            failed = original in active and original not in confirmed
            if not scheduled:
                counts["displaced"] += 1
            if failed:
                counts["unconfirmed"] += 1
            if not scheduled or failed:
                history.append(dict(id=key, previous=original, scheduled=scheduled,
                                    paired=original in row["paired"], planned=row["planned"],
                                    repeat=sorted(s.status for s in active.get(original, ())),
                                    alternatives=selected))
                if not selected:
                    counts["without_alternative"] += 1
        elif confirmed:
            leads.append(dict(id=key, profiles=sorted(confirmed), selected=selected, planned=row["planned"]))
            if not selected:
                counts["unscheduled_leads"] += 1
        else:
            if candidate := reopened_inputs(old, row, changed, updated, active):
                reopened.append(candidate)
            for name, trial in scheduled_candidates(old, row, active, changed, stale):
                candidates[name].append(trial)
    outstanding = [trial for group in candidates.values() for trial in group]
    counts.update(paired=sum(bool(row["paired"]) for row in table), planned=sum(len(row["planned"]) for row in table),
                  credited_in_archive=sum(bool(row["credit"]) for row in base.rows), pilot_leads=len(leads),
                  changed_without_retry=sum(map(len, pending.values())), conflicting_repeats=len(conflicts),
                  candidate_sites=len({trial["id"] for trial in outstanding}), candidate_pairs=len(outstanding),
                  reopened_sites=len(reopened), reopened_pairs=sum(
                      len(r["newly_paired"]) + len(r["edited"]) for r in reopened),
                  blocking_pilot_trials=len(blockers), scheduled_blockers=sum(b["scheduled"] for b in blockers))
    return dict(purpose="pilot-schedule-preview-no-score", denominator=len(table), hybrid=budget,
                pilot_outcomes=outcomes, blocking_trials=blockers, reopened=reopened,
                counts=counts, profile_order=order, refreshed=sorted(updated), frozen=sorted(reach.keys() - updated.keys()),
                candidates=candidates, candidate_reasons=Counter(trial["reason"] for trial in outstanding),
                stale_frozen=sorted(stale), missing=sorted(PROFILE_NAMES - {"js"} - reach.keys()),
                at_risk=history, pilot_leads=leads, conflicts=conflicts, pending_repeats=pending)


def main():
    parser = ArgumentParser(description=__doc__)
    fields = ("CHECKOUT", "ARCHIVE", "BUNDLE_ID", "PLAN_ID", "RESULTS_SHA", "SUMMARY_SHA")
    parser.add_argument("--campaign", nargs=6, required=True, metavar=fields, help="Full fresh JVM hybrid baseline")
    parser.add_argument("--pilot", action="append", nargs=6, required=True, metavar=fields,
                        help="Current fixture on the same compiler and inventory. Repeat per verified pilot.")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    inputs = [args.campaign, *args.pilot]
    if args.out.exists() or any(args.out.resolve().is_relative_to(Path(spec[1]).resolve()) for spec in inputs):
        parser.error("Choose fresh output outside the archives")
    result = preview(load(args.campaign, campaign=True), (load(spec) for spec in args.pilot))
    result["evidence"] = [dict(zip(("bundle", "plan", "results", "summary"), spec[2:], strict=True)) for spec in inputs]
    with args.out.open("x") as stream:
        json.dump(result, stream, sort_keys=True, indent=2)
        stream.write("\n")
    fields = ("counts", "candidate_reasons", "pilot_outcomes", "stale_frozen", "missing")
    print(json.dumps({k: result[k] for k in fields}, indent=2))


if __name__ == "__main__":
    main()
