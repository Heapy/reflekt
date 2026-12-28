"""Rank untried, paired consumer inputs for surviving mutations. Never compute a combined score."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
from fractions import Fraction
from hashlib import sha256
import importlib.util
import json
from pathlib import Path
import sys

# Replay with the pinned launcher's modules from the trusted original checkout.
if __name__ == "__main__":
    sys.path.insert(0, str(Path.cwd() / "integration"))

from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, VERSIONS
from compiler_profile_grade import BLOCKING, current, executed
from compiler_profile_inputs import LIBRARIES, PARTIAL, PROFILES
from compiler_profile_routes import passes


def controls(name):
    """K2 invocations for an independent single-profile pilot, including its binary dependencies."""
    external = name == "suite" or bool(PROFILES[name][1])
    return len(VERSIONS) * (4 * passes(name) + external + (name in PARTIAL) + (name in LIBRARIES))


def scopes(site):
    method = (site["owner"], site["method"], site.get("descriptor"))
    files = frozenset(t["path"] for t in site["targets"].values())
    return method, files


def rank(plan, ledger, profiles, budget):
    if type(budget) is not int or budget < 1:
        raise ValueError("Choose a positive K2 invocation budget")
    # Reject stale, duplicate, one-sided and incomplete evidence before it affects the schedule.
    current(plan, ledger, {r["id"]: r["observations"] for r in ledger}, profiles, pilot=True)
    by_id = {s["id"]: scopes(s) for s in plan["sites"] if s["scope"] == "body"}
    hits = defaultdict(set)
    wins, trials, blocking = Counter(), Counter(), Counter()
    decisions = {}
    pending = []
    for row in ledger:
        key, observed = row["id"], row["observations"]
        proof = executed(row, observed)
        credit = dict(profile=proof[0], witness=proof[1]) if proof else None
        if row["credit"] != credit:
            raise ValueError(f"Unverified credit for {key}")
        for scope in by_id[key]:
            for profile in row["paired"]:
                hits[scope, profile].add(key)
            trials.update((scope, name) for name in observed)
            if proof:
                wins[scope, proof[0]] += 1
        statuses = [trial["status"] for trial in observed.values()]
        blockers = [status for status in statuses if status in BLOCKING]
        blocking.update(blockers)
        if blockers:
            reason = "blocked"
        elif proof:
            reason = "credited"
        elif not row["paired"]:
            reason = "uncovered"
        elif not observed:
            reason = "deferred"
        elif "survived" not in statuses:
            reason = "errors_only"
        elif observed.keys() == set(row["paired"]):
            reason = "exhausted"
        else:
            pending.append(row)
            reason = "budget"
        decisions[key] = dict(id=key, reason=reason)

    options = defaultdict(list)
    for row in pending:
        key, observed = row["id"], row["observations"]
        contexts = by_id[key]
        used = [set().union(*(hits[scope, name] for name in observed)) for scope in contexts]
        for name in set(row["paired"]) - observed.keys():
            stats = [[wins[scope, name], trials[scope, name], len(hits[scope, name] - visited)]
                     for scope, visited in zip(contexts, used)]
            # Prefer demonstrated sensitivity in this exact method, then source file. Include
            # unsuccessful trials and discount single observations. Break ties with new reach.
            sensitivity = tuple(Fraction(-won, attempts + 1) for won, attempts, _ in stats)
            novelty = tuple(-added for _, _, added in stats)
            options[name].append((sensitivity + novelty, key, stats))

    # Each input has one marginal cost until its controls have been paid. Reprice the best
    # remaining candidate per input after each selection and discard other offers for that ID.
    count = sum(map(len, options.values()))
    for queue in options.values():
        queue.sort(reverse=True)
    groups = defaultdict(list)
    fixed = marked = 0
    while True:
        candidates = []
        for name, queue in options.items():
            while queue and decisions[queue[-1][1]]["reason"] != "budget":
                queue.pop()
            setup = 0 if name in groups else controls(name)
            marginal = setup + 2 * len(VERSIONS) * passes(name)
            if not queue or fixed + 2 * marked + marginal > budget:
                continue
            priority, key, stats = queue[-1]
            candidates.append((tuple(Fraction(v, marginal) for v in priority), marginal, name, key, stats, setup))
        if not candidates:
            break
        _, _, name, key, stats, setup = min(candidates)
        fixed += setup
        marked += len(VERSIONS) * passes(name)
        groups[name].append(key)
        decisions[key].update(reason="scheduled", profile=name, method=stats[0], file=stats[1])
    return dict(denominator=len(ledger), blocking=dict(blocking), budget=budget, options=count,
                control_calls=fixed, marked_calls=marked, maximum_calls=fixed + marked * 2,
                groups=[["--profiles", name, "--hybrid", "1", "--shards", "1", "--pilot-sites", *ids]
                        for name, ids in groups.items()],
                reasons=dict(Counter(d["reason"] for d in decisions.values())), decisions=list(decisions.values()))


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--archive", required=True, type=Path)
    parser.add_argument("--id", required=True)
    parser.add_argument("--plan-id", required=True)
    parser.add_argument("--results-sha", required=True)
    parser.add_argument("--summary-sha", required=True)
    parser.add_argument("--budget", type=int, required=True, help="Maximum number of K2 invocations")
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    archive, out = args.archive.resolve(), args.out.resolve()
    if out.exists() or out.is_relative_to(archive) or ROOT.is_relative_to(archive):
        raise ValueError("Keep the trusted checkout and fresh output separate from archived inputs")
    replay = Path(__file__).with_name("recheck_compiler_profiles.py")
    spec = importlib.util.spec_from_file_location("verified_replay", replay)
    verifier = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(verifier)
    plan, manifest, _ = verifier.verify(archive, args.id, args.plan_id, args.results_sha, args.summary_sha)
    data = (archive / "profile-results.json").read_bytes()
    if sha256(data).hexdigest() != args.results_sha:
        raise ValueError("Ledger changed after replay")
    result = rank(plan, json.loads(data), manifest["profiles"], args.budget)
    result.update(bundle=args.id, plan=args.plan_id, results=args.results_sha, summary=args.summary_sha)
    out.parent.mkdir(parents=True, exist_ok=True)
    save(out, result)
    print(json.dumps({k: v for k, v in result.items() if k not in {"decisions", "groups"}}, indent=2))
    return int(bool(result["blocking"]))


if __name__ == "__main__":
    raise SystemExit(main())
