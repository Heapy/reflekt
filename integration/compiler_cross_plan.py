"""Suggest fresh pilots from a different compiler revision. No credit crosses plans."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
from hashlib import sha256
import json
from pathlib import Path

from compiler_mutation.plan import VERSIONS, digest
from compiler_pilot_deltas import read_ledger


def coordinates(site):
    # Source edits can move a site to a different line or reuse an ID at a different
    # instruction. Equal offsets are a selection hint, never a proof of equivalence.
    positions = tuple((site["targets"][v]["path"], site["targets"][v]["instruction"]) for v in VERSIONS)
    return site["owner"], site["method"], site["descriptor"], site["operation"], site["opcode"], positions


def inventory(plan, ledger, extra):
    bodies = [s for s in plan["sites"] if s["scope"] == "body"]
    sites = {s["id"]: s for s in bodies}
    if (not sites or plan["population"] != "full" or plan["versions"] != list(VERSIONS) or
            len(sites) != len(bodies) or sorted(sites) != plan["selected"] or
            [r["id"] for r in ledger] != plan["selected"] or not extra.keys() <= sites.keys()):
        raise ValueError("Expected a complete paired body inventory and its ordered ledger")
    result = {}
    for slot, row in enumerate(ledger):
        key = row["id"]
        site = sites[key]
        where = coordinates(site)
        if (where in result or (slot, site["method"], site["operation"]) !=
                (row["slot"], row["method"], row["operation"])):
            raise ValueError(f"Ambiguous or stale site {key}")
        prior = extra.get(key, {})
        observed = row["observations"]
        original = [[p, trial["status"]] for p, trial in observed.items()]
        if prior and sorted(prior["before"]) != sorted(original):
            raise ValueError(f"Prior trials differ for {key}")
        trials = original + prior.get("after", [])
        profiles = {w["profile"] for w in prior.get("witnesses", [])}
        if row["credit"]:
            profiles.add(row["credit"]["profile"])
        if not profiles <= {p for p, status in trials if status in {"value_change", "diagnostic_change"}}:
            raise ValueError(f"Missing positive trial for {key}")
        result[where] = dict(id=key, slot=slot, paired=set(row["paired"]), tried={p for p, _ in trials},
                             witnesses=profiles)
    return result


def pinned_report(report_file, report_sha):
    data = Path(report_file).read_bytes()
    if sha256(data).hexdigest() != report_sha:
        raise ValueError("Replay report differs from its pin")
    return json.loads(data)


def read_campaign(plan_file, archive, report_file, report_sha):
    report = pinned_report(report_file, report_sha)
    plan = json.loads(Path(plan_file).read_bytes())
    if report["plan"] != digest(plan) or report["denominator"] != len(plan["selected"]):
        raise ValueError("Replay and compiler plan differ")
    if report["purpose"] == "campaign-followup-no-score":
        baseline, = report["pilots"]["before"]
        extra = report["sites"]
    elif report["purpose"] == "survivor-triage-no-score":
        baseline, extra = report, {}
    else:
        raise ValueError("Expected raw campaign replay or campaign follow-ups")
    ledger = read_ledger(Path(archive), baseline["results"])
    return report["plan"], inventory(plan, ledger, extra)


def method_sites(rows):
    shapes = defaultdict(set)
    for owner, method, descriptor, operator, opcode, positions in rows:
        shapes[owner, method, descriptor].add((operator, opcode, positions))
    return shapes


def propose(source, target):
    old_id, old = source
    new_id, new = target
    by_id = {v["id"]: k for k, v in old.items()}
    moved = sum(v["id"] in by_id and by_id[v["id"]] != k for k, v in new.items())
    old_methods, new_methods = method_sites(old), method_sites(new)
    profiles = defaultdict(list)
    counts = Counter()
    common = old.keys() & new.keys()
    # A new guard can occupy an old offset. Require every mutation position
    # in the enclosing JVM method to agree before proposing its witnesses.
    matched = [k for k in common if old_methods[k[:3]] == new_methods[k[:3]]]
    for where in sorted(matched, key=lambda k: new[k]["slot"]):
        previous, current = old[where], new[where]
        if current["witnesses"]:
            continue
        for profile in sorted(previous["witnesses"] - current["tried"]):
            reach = "paired" if profile in current["paired"] else "check_coverage"
            counts[reach] += 1
            profiles[profile].append(dict(source=previous["id"], target=current["id"], slot=current["slot"],
                                          reach=reach))
    return dict(purpose="cross-plan-proposals-no-score", source=old_id, target=new_id,
                source_bodies=len(old), target_bodies=len(new), shared_coordinates=len(common),
                matched_method_sites=len(matched),
                shared_ids_with_different_coordinates=moved, proposals=counts, profiles=profiles)


def main():
    parser = ArgumentParser(description=__doc__)
    for side in ("--source", "--target"):
        parser.add_argument(side, required=True, nargs=4, metavar=("PLAN", "ARCHIVE", "REPLAY", "REPLAY_SHA256"))
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    result = propose(read_campaign(*args.source), read_campaign(*args.target))
    with args.out.open("x") as stream:
        json.dump(result, stream, indent=2, sort_keys=True)
        stream.write("\n")
    print(json.dumps({k: v for k, v in result.items() if k != "profiles"}, indent=2))


if __name__ == "__main__":
    main()
