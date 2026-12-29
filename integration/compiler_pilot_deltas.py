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


def replay(plan, checkout, archive, bundle, results, summary):
    """The trusted checkout is explicit. Never select Python code from the evidence."""
    root, folder = Path(checkout).resolve(strict=True), Path(archive).resolve(strict=True)
    if root.is_relative_to(folder) or not (root / "integration/recheck_compiler_profiles.py").is_file():
        raise ValueError("Expected a separate trusted dispatcher checkout")
    # Two pilots can have different fixtures and observers on the same compiler. Isolate their imports.
    subprocess.run([sys.executable, "-I", "-B", Path(__file__).resolve(), "verify", folder,
                    bundle, plan, results, summary], cwd=root, stdout=subprocess.DEVNULL, check=True)
    return read_ledger(folder, results)


def verify(archive, bundle, plan, results, summary):
    folder = Path(archive).resolve(strict=True)
    if Path.cwd().is_relative_to(folder):
        raise ValueError("Never load the verifier from a pilot archive")
    sys.path.insert(0, str(Path.cwd() / "integration"))
    from recheck_compiler_profiles import verify as check
    _, manifest, _ = check(folder, bundle, plan, results, summary)
    if not manifest["options"].get("pilot_sites"):
        raise ValueError("Expected an explicit site pilot")


def compare(before, after):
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

    old, prior = index(before)
    new, current = index(after)
    common = old.keys() & new.keys()
    if not common:
        raise ValueError("Pilots need at least one site actually tested on both sides")
    states = {}
    for key in sorted(common):
        if key in prior:
            state = "retained" if key in current else "lost"
        else:
            state = "added" if key in current else "uncredited"
        states[key] = dict(state=state, before=old[key], after=new[key],
                           previous=prior.get(key, []), witnesses=current.get(key, []))
    return dict(purpose="paired-pilot-deltas-no-score", denominator=len(population), compared=len(common),
                before_only=sorted(old.keys() - common), after_only=sorted(new.keys() - common),
                counts=Counter(r["state"] for r in states.values()), sites=states)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--plan-id", required=True, help="Common full plan digest for all pilots")
    for side in ("before", "after"):
        parser.add_argument("--" + side, action="append", required=True, nargs=5,
                            metavar=("CHECKOUT", "ARCHIVE", "BUNDLE_ID", "RESULTS_SHA", "SUMMARY_SHA"))
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    out = args.out.resolve()
    if out.exists() or any(out.is_relative_to(Path(group[1]).resolve()) for group in args.before + args.after):
        parser.error("Choose fresh output outside the pilot archives")
    pins = {}
    for side in ("before", "after"):
        pins[side] = [dict(bundle=b, results=r, summary=s) for _, _, b, r, s in getattr(args, side)]

    def ledgers(groups):
        for group in groups:
            yield replay(args.plan_id, *group)

    result = compare(ledgers(args.before), ledgers(args.after))
    result.update(plan=args.plan_id, pilots=pins)
    with out.open("x") as target:
        json.dump(result, target, indent=2, sort_keys=True)
        target.write("\n")
    print(json.dumps({k: v for k, v in result.items() if k not in {"sites", "pilots"}}, indent=2))


if __name__ == "__main__":
    if sys.argv[1:2] == ["verify"]:
        verify(*sys.argv[2:])
    else:
        main()
