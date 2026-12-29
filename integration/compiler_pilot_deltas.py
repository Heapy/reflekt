"""Replay targeted pilots under their original trusted launchers. Compare credits on one complete compiler plan."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import sys


def read_ledger(archive, expected):
    data = (archive / "profile-results.json").read_bytes()
    if sha256(data).hexdigest() != expected:
        raise ValueError("Pilot ledger differs from its independent pin")
    return json.loads(data)


def replay(plan, checkout, archive, bundle, results, summary, *, campaign=False):
    """The trusted checkout is explicit. Never select Python code from the evidence."""
    root, folder = Path(checkout).resolve(strict=True), Path(archive).resolve(strict=True)
    if root.is_relative_to(folder) or not (root / "integration/recheck_compiler_profiles.py").is_file():
        raise ValueError("Expected a separate trusted dispatcher checkout")
    # Two pilots can have different fixtures and observers on the same compiler. Isolate their imports.
    action = "verify-campaign" if campaign else "verify"
    subprocess.run([sys.executable, "-I", "-B", Path(__file__).resolve(), action, folder,
                    bundle, plan, results, summary], cwd=root, stdout=subprocess.DEVNULL, check=True)
    return read_ledger(folder, results)


def require_campaign(options, summary):
    if (any(options.get(name) is not None for name in ("pilot_sites", "pilot", "max_sites", "per_site"))
            or not summary["current_score"]["eligible"] or summary["planned_sites"] != summary["paired_sites"]):
        raise ValueError("Expected an eligible full campaign covering all paired sites")


def verify(archive, bundle, plan, results, summary, *, campaign=False):
    folder = Path(archive).resolve(strict=True)
    if Path.cwd().is_relative_to(folder):
        raise ValueError("Never load the verifier from a pilot archive")
    sys.path.insert(0, str(Path.cwd() / "integration"))
    from recheck_compiler_profiles import verify as check
    _, manifest, _ = check(folder, bundle, plan, results, summary)
    if campaign:
        data = (folder / "summary.json").read_bytes()
        if sha256(data).hexdigest() != summary:
            raise ValueError("Campaign summary differs from its independent pin")
        require_campaign(manifest["options"], json.loads(data))
    elif not manifest["options"].get("pilot_sites"):
        raise ValueError("Expected an explicit site pilot")


def compare(before, after, *, campaign=False):
    """A site has one vote, regardless of how many profiles, witnesses or pilots observed it."""
    population = None

    def index(ledgers):
        nonlocal population
        attempts = defaultdict(list)
        credits = defaultdict(list)
        for ledger in ledgers:
            keys = [r["id"] for r in ledger]
            if not keys or keys != sorted(set(keys)) or (population is not None and keys != population):
                raise ValueError("The complete ordered mutation inventories must match")
            population = keys
            for row in ledger:
                if row["observations"]:
                    attempts[row["id"]].extend([name, trial["status"]] for name, trial in row["observations"].items())
                if row["credit"]:
                    credits[row["id"]].append(row["credit"])
        return attempts, credits

    if campaign:
        baseline, = before
        before = [baseline]
    old, prior = index(before)
    new, current = index(after)
    common = old.keys() & new.keys()
    if not common and not campaign:
        raise ValueError("Pilots need at least one site actually tested on both sides")
    if not new:
        raise ValueError("Expected a follow-up trial")
    states = {}
    for key in sorted(new if campaign else common):
        if key in prior:
            state = "retained" if key in current else "lost"
        else:
            state = "added" if key in current else "uncredited"
        states[key] = dict(state=state, before=old.get(key, []), after=new[key],
                           previous=prior.get(key, []), witnesses=current.get(key, []))
    if campaign:
        for row in baseline:
            if row["id"] in states:
                states[row["id"]]["availability"] = row["availability"]
        return dict(purpose="campaign-followup-no-score", denominator=len(population), compared=len(states),
                    historical_credits=len(prior), previously_untested=sorted(new.keys() - common),
                    counts=Counter(r["state"] for r in states.values()), sites=states)
    return dict(purpose="paired-pilot-deltas-no-score", denominator=len(population), compared=len(common),
                before_only=sorted(old.keys() - common), after_only=sorted(new.keys() - common),
                counts=Counter(r["state"] for r in states.values()), sites=states)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--plan-id", required=True, help="Common full plan digest for all pilots")
    fields = ("CHECKOUT", "ARCHIVE", "BUNDLE_ID", "RESULTS_SHA", "SUMMARY_SHA")
    baseline = parser.add_mutually_exclusive_group(required=True)
    baseline.add_argument("--before", action="append", nargs=5, metavar=fields)
    baseline.add_argument("--campaign", nargs=5, metavar=fields, help="Compare against one full archived campaign")
    parser.add_argument("--after", action="append", required=True, nargs=5, metavar=fields)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.campaign:
        args.before = [args.campaign]
    out = args.out.resolve()
    if out.exists() or any(out.is_relative_to(Path(group[1]).resolve()) for group in args.before + args.after):
        parser.error("Choose fresh output outside the pilot archives")
    pins = {}
    for side in ("before", "after"):
        pins[side] = [dict(bundle=b, results=r, summary=s) for _, _, b, r, s in getattr(args, side)]

    def ledgers(groups, campaign=False):
        for group in groups:
            yield replay(args.plan_id, *group, campaign=campaign)

    campaign = bool(args.campaign)
    result = compare(ledgers(args.before, campaign), ledgers(args.after), campaign=campaign)
    result.update(plan=args.plan_id, pilots=pins)
    with out.open("x") as target:
        json.dump(result, target, indent=2, sort_keys=True)
        target.write("\n")
    print(json.dumps({k: v for k, v in result.items() if k not in {"sites", "pilots"}}, indent=2))


if __name__ == "__main__":
    if sys.argv[1:2] in (["verify"], ["verify-campaign"]):
        verify(*sys.argv[2:], campaign=sys.argv[1] == "verify-campaign")
    else:
        main()
