"""Group uncredited hybrid sites after raw replay. Artifact changes are triage hints only."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
from functools import lru_cache
from hashlib import sha256
import json
from pathlib import Path
import sys

# Use the trusted dispatch revision's verifier and grading rules, including its fixture contracts.
if __name__ == "__main__":
    sys.path.insert(0, str(Path.cwd() / "integration"))

from compiler_campaign import part_folder
from compiler_mutation.evidence import minimum_kills, save
from compiler_mutation.plan import ROOT, VERSIONS
from compiler_mutation.runner import normalize
from compiler_profile_grade import NO_PAIR
from decision_trace import TOTAL
from mode_diagnostics import diagnostics
from recheck_compiler_profiles import verify


def artifact_changes(archive, shards, row, profile):
    def fingerprint(folder):
        receipt = json.loads((folder / "receipt.json").read_bytes())
        return receipt["classes" if profile == "suite" else "artifact"]

    base = part_folder(archive, row["shard"], shards) / "attempts" / row["id"] / profile
    return [v for v in VERSIONS if fingerprint(base / v / "marked") !=
            fingerprint(archive / "controls" / v / profile / "control")]


def report_fields(folder):
    """Compare public summaries and messages only, after the original launcher's raw checks."""
    fields = defaultdict(Counter)
    for path in folder.glob("*.log"):
        if path.name.startswith("application"):
            continue
        log = normalize(path.read_text())
        summaries = [m.groups() for line in log.splitlines() if (m := TOTAL.search(line.rstrip()))]
        if not summaries:
            continue
        for calls, *breakdown in summaries:
            fields["calls"][path.stem, calls] += 1
            fields["breakdown"][(path.stem, *breakdown)] += 1
        if "Reflekt REPORT:" in log:
            for source, line, column, name, reason in diagnostics(log, "REPORT"):
                # Generated and incremental inputs live in different work directories on each launch.
                filename = source.replace("\\", "/").rsplit("/", 1)[-1]
                fields["warnings"][path.stem, filename, line, column, name, reason] += 1
    return fields


def report_changes(before, after):
    result = {}
    for field in sorted(before.keys() | after.keys()):
        old, new = before.get(field, Counter()), after.get(field, Counter())
        if old != new:
            result[field] = dict(removed=sorted((old - new).elements()), added=sorted((new - old).elements()))
    return result


def report_reader(archive, shards):
    cached = lru_cache(None)(report_fields)

    def changes(row, profile):
        trial = part_folder(archive, row["shard"], shards) / "attempts" / row["id"] / profile
        return {v: report_changes(cached(archive / "controls" / v / profile / "control"),
                                  report_fields(trial / v / "marked")) for v in VERSIONS}
    return changes


def report_hint(changes):
    if not any(changes.values()):
        return None
    first, second = (changes[v] for v in VERSIONS)
    if first != second:
        return "target_difference"
    return "calls_or_warnings" if {"calls", "warnings"} & first.keys() else "breakdown_only"


def classify(row, changes, reports=None):
    """Keep mixed outcomes visible. A clean run can accompany errors on other inputs."""
    statuses = {name: result["status"] for name, result in row["observations"].items()}
    modified = {name: changes(row, name) for name, state in statuses.items() if state == "survived"}
    deltas = {}
    if reports:
        for name in modified:
            difference = reports(row, name)
            hint = report_hint(difference)
            if hint:
                deltas[name] = dict(hint=hint, changes=difference)
    if not modified:
        artifacts = "no_survival"
    elif any(len(versions) == len(VERSIONS) for versions in modified.values()):
        artifacts = "both_changed"
    elif any(modified.values()):
        artifacts = "one_changed"
    else:
        artifacts = "unchanged"
    return dict(id=row["id"], source=row["source"], method=row["method"], operation=row["operation"],
                availability=row["availability"], outcomes=sorted(set(statuses.values())), trials=statuses,
                remaining=sorted(set(row["paired"]) - statuses.keys()), artifacts=artifacts, changed_targets=modified,
                report_deltas=deltas)


def summarize(plan, ledger, changes, reports=None):
    sites = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}
    if sorted(sites) != plan["selected"] or plan["selected"] != [row["id"] for row in ledger]:
        raise ValueError("Expected the complete replayed body inventory")
    groups = {key: defaultdict(Counter) for key in ("area", "file", "method", "operation")}
    rows = []
    for row in ledger:
        if row["credit"]:
            continue
        entry = classify(row, changes, reports)
        site = sites[row["id"]]
        entry.update(area=site["area"], owner=site["owner"], descriptor=site["descriptor"])
        rows.append(entry)
        files = sorted({target["path"] for target in site["targets"].values()})
        labels = dict(area=site["area"], file=", ".join(files), operation=row["operation"],
                      method=f'{site["owner"]}.{site["method"]}{site["descriptor"]}')
        for axis, key in labels.items():
            groups[axis][key].update(["sites", entry["availability"], entry["artifacts"], *entry["outcomes"]])

    states = Counter(row["availability"] for row in rows)
    reached = len(sites) - sum(states[s] for s in NO_PAIR)
    # Sensitivity analysis: reopen every exhausted site with any failure or inconclusive result.
    clean = sum(r["availability"] == "exhausted" and r["outcomes"] == ["survived"] for r in rows)
    return dict(purpose="survivor-triage-no-score", denominator=len(sites), minimum=minimum_kills(len(sites)),
                uncredited=len(rows), availability=states, paired=reached,
                frozen_ceiling=reached - states["exhausted"], clean_only_ceiling=reached - clean,
                remaining_pairs=sum(len(r["remaining"]) for r in rows),
                outcomes=Counter(s for r in rows for s in r["outcomes"]),
                trials=Counter(s for r in rows for s in r["trials"].values()),
                report_hints=Counter(hint for r in rows
                                     for hint in sorted({d["hint"] for d in r["report_deltas"].values()})),
                artifacts=Counter(r["artifacts"] for r in rows), groups=groups, sites=rows)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--archive", required=True, type=Path)
    parser.add_argument("--id", required=True)
    parser.add_argument("--plan-id", required=True)
    parser.add_argument("--results-sha", required=True)
    parser.add_argument("--summary-sha", required=True)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    archive, out = args.archive.resolve(), args.out.resolve()
    if out.exists() or out.is_relative_to(archive) or ROOT.is_relative_to(archive):
        parser.error("Use a trusted checkout and fresh output separate from evidence")
    plan, manifest, _ = verify(archive, args.id, args.plan_id, args.results_sha, args.summary_sha)
    data = (archive / "profile-results.json").read_bytes()
    if sha256(data).hexdigest() != args.results_sha:
        raise ValueError("Ledger changed after replay")
    shards = manifest["options"]["shards"]
    result = summarize(plan, json.loads(data), lambda row, profile: artifact_changes(archive, shards, row, profile),
                       report_reader(archive, shards))
    result.update(bundle=args.id, plan=args.plan_id, results=args.results_sha, summary=args.summary_sha)
    out.parent.mkdir(parents=True, exist_ok=True)
    save(out, result)
    print(json.dumps({k: v for k, v in result.items() if k not in {"sites", "groups"}}, indent=2))


if __name__ == "__main__":
    main()
