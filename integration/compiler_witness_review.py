"""Check a full hybrid dispatch against all pinned historical detectors. Advisory only."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
import json
from pathlib import Path

from compiler_branch_paths import default_asm
from compiler_control_review import load_dispatch, scheduled_witnesses
from compiler_cross_plan import pinned_report, read_campaign
from compiler_incremental_score import classify, evidence, load_inventory
from compiler_mutation.plan import digest
from compiler_pilot_deltas import replay
from compiler_profile_hybrid import plan_inputs
from compiler_profile_inputs import PROFILE_NAMES


def pilot_leads(campaign, rows, reports):
    """Keep cross-host leads tied to one full replay. Only a fresh dispatch can confirm them."""
    if campaign["purpose"] != "survivor-triage-no-score":
        raise ValueError("Pilot leads require the original survivor replay")
    base = {key: campaign[key] for key in ("bundle", "results", "summary")}
    survivors = {row["id"]: row for row in campaign["sites"]}
    known = {row["id"] for row in rows if row["witnesses"]}
    size = campaign["denominator"]
    if (len(survivors) != campaign["uncredited"] or known & survivors.keys() or
            known | survivors.keys() != {row["id"] for row in rows} or len(known) + len(survivors) != size):
        raise ValueError("Survivor IDs differ from the campaign ledger")
    sources, mixed = {}, []
    profiles, origins = defaultdict(set), defaultdict(list)
    for pin, report in sorted(reports.items()):
        evidence = report["evidence"]
        if (report["purpose"] != "incremental-method-report-advisory" or report["base"] != campaign["plan"]
                or report["categories"] != {"unchanged": size} or report["inventory"] != size
                or report["removed_method_sites"] or report["denominator"] != 0
                or len(evidence) < 2 or evidence[0] != dict(base, kind="campaign", side="base")
                or any(item["kind"] != "pilot" or item["side"] != "head" for item in evidence[1:])):
            raise ValueError("Expected head pilots against this exact campaign and complete unchanged inventory")
        previous = report["previous_witnesses"]
        if (len(previous) != len(known) or {row["base"] for row in previous} != known or
                any(row["head"] != row["base"] for row in previous)):
            raise ValueError("Earlier witnesses do not match the campaign")
        sources[pin] = report["head"]
        added = report["first_witnesses"]
        if (len({row["base"] for row in added}) != len(added) or
                Counter(row["state"] for row in added) != report["first_witness_counts"]):
            raise ValueError("Incomplete or duplicate first witnesses")
        for row in added:
            site = row["base"]
            names = row["current"]
            if (site not in survivors or row["head"] != site or not isinstance(names, list) or not names
                    or not all(isinstance(name, str) and name for name in names) or names != sorted(set(names))
                    or row["state"] not in {"mixed", "not_paired", "paired_pending", "same_profile_survived",
                                           "other_profile_survived", "unconfirmed"}
                    or row["previous"] != {p: [s] for p, s in survivors[site]["trials"].items()}):
                raise ValueError("Lead differs from the original uncredited position")
            if row["state"] == "mixed":
                mixed.append(dict(id=site, report=pin, profiles=names))
                continue
            profiles[site].update(names)
            origins[site].append(pin)
    return dict(reports=sources, mixed=mixed, distinct=len(profiles),
                availability=Counter(survivors[key]["availability"] for key in profiles),
                positions=[dict(id=k, profiles=sorted(profiles[k]), reports=origins[k]) for k in sorted(profiles)])


def histories(specs, asm, supplements, summaries):
    grouped = defaultdict(dict)
    for path, pin in supplements:
        report = pinned_report(path, pin)
        grouped[report["base"]][pin] = report
    for archive, jar, report, pin in specs:
        plan = Path(archive) / "current-plan.json"
        plan_id, rows = read_campaign(plan, archive, report, pin)
        if plan_id in grouped:
            summary = pilot_leads(pinned_report(report, pin), rows.values(), grouped.pop(plan_id))
            summaries[plan_id] = summary
            by_id = {row["id"]: row for row in rows.values()}
            for lead in summary["positions"]:
                by_id[lead["id"]]["witnesses"].update(lead["profiles"])
        yield load_inventory((plan, jar, plan_id), asm), rows.values(), pin
    if grouped:
        raise ValueError("Each pilot comparison needs its matching --history campaign")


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


def compare_routing(routes, checks, order, budget):
    """Run the current planner on the frozen paired inputs before consulting any detectors."""
    if type(budget) is not int or budget < 1 or len(order) != len(set(order)) or set(order) - PROFILE_NAMES:
        raise ValueError("Expected the dispatcher's input order and hybrid limit")
    candidate = [dict(row, planned=[]) for row in routes]
    plan_inputs(candidate, order, budget)
    planned, changes = {}, Counter()
    for old, new in zip(routes, candidate, strict=True):
        names = new["planned"]
        if (len(names) != len(old["planned"]) or len(names) != min(budget, len(old["paired"]))
                or len(names) != len(set(names))
                or not set(names) <= set(old["paired"])):
            raise ValueError("Current planner did not preserve the paired budget")
        if set(old["planned"]) != set(names):
            changes["different_inputs"] += 1
        elif old["planned"] != names:
            changes["reordered"] += 1
        planned[old["id"]] = old["planned"], names

    history = {"restored": [], "displaced": []}
    for row in checks:
        key, known = row["head"], set(row["previous"])
        before, after = planned[key]
        old, new = known.intersection(before), known.intersection(after)
        if bool(old) != bool(new):
            history["restored" if new else "displaced"].append(
                dict(id=key, previous=sorted(known), frozen=before, proposed=after))
    return dict(hybrid=budget, changed=changes, **history), planned


def review(head, histories, dispatch, ledger=None, *, planner=None):
    profiles, routes = dispatch
    sources, checks = previous(head, histories)
    if [r["id"] for r in routes] != head[0]["selected"]:
        raise ValueError("Incomplete dispatch or different head inventory")
    schedule = scheduled_witnesses(checks, routes)
    result = dict(purpose="historical-witness-review-no-score", head=digest(head[0]),
                  denominator=len(routes), sources=sources, tracked=len(checks), schedule=schedule)
    if planner is not None:
        order, limit = planner
        if set(order) != profiles:
            raise ValueError("Dispatcher profiles differ from the verified controls")
        result["routing"], proposed = compare_routing(routes, checks, order, limit)
    if ledger is None:
        return result

    # Compare only the independently merged campaign. Earlier pilots are leads, never head evidence.
    _, trials, credited, _ = evidence(head[0], [(profiles, ledger)])
    for route, row in zip(routes, ledger, strict=True):
        if any(row.get(k) != v for k, v in route.items()) or not row["observations"].keys() <= set(route["planned"]):
            raise ValueError("Merged trials differ from the verified schedule")
    if planner is not None:
        result["routing"]["head_displaced"] = [
            dict(id=key, previous=sorted(names), frozen=proposed[key][0], proposed=proposed[key][1])
            for key, names in sorted(credited.items()) if names and names.isdisjoint(proposed[key][1])
        ]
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
    parser.add_argument("--pilot-leads", nargs=2, action="append", default=[], metavar=("COMPARISON", "SHA256"),
                        help="Also track new detectors from pinned incremental pilot comparisons on a historical "
                             "inventory. Requires that campaign's survivor replay. No head trials or score.")
    parser.add_argument("--controls", nargs=4, required=True, metavar=("CHECKOUT", "BUNDLE", "BUNDLE_ID", "PLAN_ID"))
    parser.add_argument("--results", nargs=3, metavar=("ARCHIVE", "RESULTS_SHA256", "SUMMARY_SHA256"),
                        help="Additionally replay the merged results from this same full dispatch")
    parser.add_argument("--compare-routing", action="store_true",
                        help="Check the current planner at the same budget using only the verified frozen controls")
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
    planner = None
    if args.compare_routing:
        request = json.loads((Path(folder) / "manifest.json").read_bytes())
        if digest(request) != bundle:
            raise ValueError("Dispatch inputs changed after replay")
        planner = request["profiles"], request["options"]["hybrid"]
    compiler = Path(folder) / "compiler"
    head = load_inventory((compiler / "plan.json", compiler / "compiler.jar", plan_id), asm)
    ledger = None
    if args.results:
        archive, results, summary = args.results
        ledger = replay(plan_id, checkout, archive, bundle, results, summary, campaign=True)
    summaries = {}
    prior = histories(args.history, asm, args.pilot_leads, summaries)
    result = review(head, prior, dispatch, ledger, planner=planner)
    if summaries:
        result["pilot_leads"] = summaries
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
