"""Exhaust selected remaining JVM inputs on a pinned compiler. Cross-host diagnostics never amend a score."""
from argparse import ArgumentParser
from collections import Counter
from hashlib import sha256
import json
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory

# The dispatch checkout supplies every launcher, fixture, replay and grading rule.
if __name__ == "__main__":
    sys.path.insert(0, str(Path.cwd() / "integration"))

import compiler_audit as audit
import compiler_campaign as campaign
import compiler_shards as shards
from compiler_followup import controls as setup_cost
from compiler_mutation import evidence
from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, VERSIONS, digest
from compiler_mutation.runner import artifact
from compiler_profile_control import controls, equal, load, payload
from compiler_profile_grade import NO_PAIR, executed
from compiler_profile_inputs import ADAPTER_PROFILES
from compiler_profile_routes import passes
from compiler_profile_shards import replay_jobs, run_cases
from recheck_compiler_profiles import verify

RESOURCE = re.compile(rb"OutOfMemoryError|StackOverflowError|unable to create native thread|fatal error has been detected"
                      rb"|Java heap space|No space left on device|Could not create the Java Virtual Machine", re.I)


def conclusive(trials, root):
    """Treat errors only as spent inputs. Reopen ambiguous, interrupted and resource-limited trials."""
    for name, result in trials.items():
        if result["status"] == "survived":
            continue
        if result["status"] not in {"application_error", "compiler_error"}:
            return False
        # A signal or resource failure can leave little or no text on disk.
        versions = result.get("versions", {})
        if set(versions) != set(VERSIONS) or any(
                v["status"] != result["status"] or v.get("failure") or v.get("exit") not in {None, 0, 1, 2}
                for v in versions.values()):
            return False
        for version in VERSIONS:
            logs = list((root / name / version / "marked").glob("*.log"))
            if not logs or any(RESOURCE.search(p.read_bytes()) for p in logs):
                return False
    return bool(trials)


def selection(ledger, remaining, limit, prior):
    rows = []
    for row in ledger:
        if row["availability"] != "untried" or row["credit"]:
            continue
        names = sorted(set(row["paired"]) - row["observations"].keys())
        if len(names) == remaining and sum(map(passes, names)) <= limit and prior(row):
            rows.append(dict(row, planned=names))
    return rows


def bounds(ledger, rows, results, prior, fresh):
    """Reopen all dubious exhaustions, then show the effect of reopening even ordinary failures."""
    if sorted(results) != [r["id"] for r in rows]:
        raise ValueError("Missing or unexpected residual trial")
    paired = sum(r["availability"] not in NO_PAIR for r in ledger)
    closed = {r["id"]: r["observations"] for r in ledger if r["availability"] == "exhausted" and prior(r)}
    previous = len(closed)
    states = {}
    for row in rows:
        key, old = row["id"], row["observations"]
        trials = results[key]
        if (row["credit"] or row["availability"] != "untried" or not prior(row)
                or row["planned"] != sorted(set(row["paired"]) - old.keys())):
            raise ValueError("Expected the entire untried suffix of a previously uncredited site")
        proof = executed(row, trials)
        if proof:
            states[key] = "witness"
        elif fresh(key, trials):
            states[key] = "exhausted"
            closed[key] = {**old, **trials}
        else:
            states[key] = "unresolved"
    clean = sum(all(t["status"] == "survived" for t in trials.values()) for trials in closed.values())
    # Retain the exact pre-target diagnostic for independent replay of its original digest.
    limits = (evidence.requirements(len(ledger)) if hasattr(evidence, "requirements")
              else dict(minimum=evidence.minimum_kills(len(ledger))))
    return dict(denominator=len(ledger), **limits, paired=paired,
                prior_exhausted=previous, residual=Counter(states.values()), ceiling=paired - len(closed),
                clean_only_ceiling=paired - clean, states=states)


def local_inputs(folder, manifest, plan, work):
    frozen, count, jar, paths = shards.restore(folder, manifest["compiler"])
    equal(frozen, plan, "frozen compiler")
    equal(count, manifest["options"]["shards"], "original worker count")
    main = {"compiler", "dsl", "runtime", "full"}
    config = work / "inputs.json"
    save(config, {v: {k: cp for k, cp in row.items() if k in main} for v, row in paths.items()})
    local, compiler = campaign.inputs(config)
    if ADAPTER_PROFILES.intersection(manifest["profiles"]):
        adapters = work / "adapters.json"
        save(adapters, {v: {k: cp for k, cp in row.items() if k not in main} for v, row in paths.items()})
        audit.load_adapters(local, adapters)
    live = campaign.build_plan(jar, local, compiler, work, "full")
    equal(live, dict(plan, execution=dict(plan["execution"], java=live["execution"]["java"])),
          "inventory, inputs and execution settings except Java host")
    return jar, local, compiler, live["execution"]


def run(args, work):
    archive, out = args.archive.resolve(), args.out.resolve()
    plan, manifest, original = verify(archive, args.id, args.plan_id, args.results_sha, args.summary_sha)
    data = (archive / "profile-results.json").read_bytes()
    equal(sha256(data).hexdigest(), args.results_sha, "verified ledger")
    ledger = json.loads(data)
    if "js" in manifest["profiles"]:
        raise ValueError("Only JVM campaigns are supported")

    def prior(row):
        part = campaign.part_folder(archive, row["shard"], manifest["options"]["shards"])
        return conclusive(row["observations"], part / "attempts" / row["id"])

    rows = selection(ledger, args.remaining, args.max_passes, prior)
    if not rows:
        raise ValueError("No matching untried sites")
    profiles = sorted({name for row in rows for name in row["planned"]})
    fixed = sum(map(setup_cost, profiles))
    marked = len(VERSIONS) * sum(passes(n) for row in rows for n in row["planned"])
    print(f"{len(rows)} sites on {len(profiles)} inputs, {fixed} control and up to {2 * marked} trial K2 calls",
          flush=True)
    jar, paths, compiler, execution = local_inputs(args.compiler.resolve(), manifest, plan, work)
    build = invoke = None
    if not args.check:
        out.mkdir(parents=True)
        build = (paths, jar, payload(plan, jar, compiler, work, set()), work / "coverage.jar")
    base = out / "controls"
    before, _ = controls(base, profiles, len(ledger), build)
    equal(before, {name: original[name] for name in profiles}, "fresh versus archived controls and hits")
    print("Matching unmodified, coverage and restored controls on both K2 versions", flush=True)
    if not args.check:
        invoke = run_cases(plan, rows, jar, compiler, work, paths, base)
    trials = out / "trials"
    results = replay_jobs(trials, rows, before, base, invoke, hybrid=True)
    estimate = bounds(ledger, rows, results, prior, lambda key, t: conclusive(t, trials / key))
    print(json.dumps({k: v for k, v in estimate.items() if k != "states"}, indent=2))
    report = dict(purpose="remaining-jvm-inputs-no-score", bundle=args.id, plan=args.plan_id,
                  results=args.results_sha, summary=args.summary_sha, host=execution, original=plan["execution"],
                  remaining=args.remaining, max_passes=args.max_passes, selection=digest(rows),
                  controls=artifact(base), trials=artifact(trials), observations=results, estimate=estimate)
    target = out / "diagnostic.json"
    if args.check:
        equal(digest(report), args.check, "independently pinned residual experiment")
        equal(load(target), report, "replayed residual observations")
    else:
        save(target, report)
    print(digest(report))


def main():
    parser = ArgumentParser(description=__doc__)
    for name in ("archive", "compiler", "out"):
        parser.add_argument("--" + name, type=Path, required=True)
    for name in ("id", "plan-id", "results-sha", "summary-sha"):
        parser.add_argument("--" + name, required=True)
    parser.add_argument("--remaining", type=int, required=True, help="Exactly this many untried paired inputs")
    parser.add_argument("--max-passes", type=int, required=True, help="Marked K2 launches per site per version")
    parser.add_argument("--check", help="Replay existing local evidence against its independent digest")
    args = parser.parse_args()
    out = args.out.resolve()
    if (args.remaining < 1 or args.max_passes < args.remaining or (not args.check and out.exists())
            or any(out.is_relative_to(p.resolve()) or ROOT.is_relative_to(p.resolve())
                   for p in (args.archive, args.compiler))):
        parser.error("Choose positive limits and a fresh output separate from the archived evidence")
    with TemporaryDirectory() as work:
        run(args, Path(work))


if __name__ == "__main__":
    main()
