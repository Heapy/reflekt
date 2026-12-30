"""Verify an archived hybrid run in its trusted checkout. Recheck public reports without changing its score."""
from argparse import ArgumentParser
from collections import Counter
import importlib.util
from inspect import signature
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

# Run from the trusted original checkout. Never import code from an evidence archive.
if __name__ == "__main__":
    sys.path.insert(0, str(Path.cwd() / "integration"))

from compiler_audit import observations as original_observations
from compiler_campaign import part_folder
from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, VERSIONS, digest, file_hash
from compiler_mutation.runner import artifact
from compiler_observability import write_map
from compiler_profile_control import controls, equal, load, sources
from compiler_profile_evidence import decide
from compiler_profile_inputs import PROFILES, units
from compiler_profile_routes import history, route, summarize
from compiler_profile_shards import aggregate, exact_entries, replay_jobs, report

# The only new behavior is in the reviewed observer beside this script. It reads the same frozen sources.
OBSERVER = Path(__file__).with_name("compiler_profile_diagnostics.py")
spec = importlib.util.spec_from_file_location("reviewed_diagnostics", OBSERVER)
reviewed = importlib.util.module_from_spec(spec)
spec.loader.exec_module(reviewed)


def verify(archive, identifier, plan_id, results_sha, summary_sha):
    manifest = load(archive / "manifest.json")
    plan = load(archive / "current-plan.json")
    if (digest(manifest) != identifier or manifest["purpose"] != "current-hybrid" or manifest["schema"] != 1
            or digest(plan) != plan_id or file_hash(archive / "profile-results.json") != results_sha
            or file_hash(archive / "summary.json") != summary_sha):
        raise ValueError("Archived hybrid run does not match the independent pins")
    equal(manifest["launcher"], sources(), "original checkout")
    for path, expected in plan["inputs"].items():
        source = (ROOT / path).resolve()
        if not source.is_relative_to(ROOT) or file_hash(source) != expected:
            raise ValueError(f"Different source for the archived compiler: {path}")
    original = manifest["original"]
    previous = ({} if original is None else
                history(archive / "original", original["plan"], original["results"], original["summary"]))
    base = archive / "controls"
    equal(artifact(base), manifest["controls"], "control artifacts")
    before, reach = controls(base, manifest["profiles"], len(plan["selected"]))
    table = route(plan, reach, previous, manifest["profiles"], **manifest["options"])
    equal(digest(table), manifest["routes"], "paired route selection")
    equal(table, load(archive / "routes.json"), "archived routes")
    equal(summarize(table, previous), load(archive / "budget.json"), "original job budget")
    count = manifest["options"]["shards"]
    if set(archive.glob("part-*")) != {part_folder(archive, i, count) for i in range(count)}:
        raise ValueError("Missing or unrelated original shards")
    parts = []
    for i in range(count):
        folder = part_folder(archive, i, count)
        exact_entries(folder, {"attempts", "part.json"})
        raw = folder / "attempts"
        subset = [row for row in table if row["shard"] == i]
        outcomes = replay_jobs(raw, subset, before, base, hybrid=True)
        actual = dict(id=identifier, index=i, count=count, results=outcomes, evidence=artifact(raw))
        equal(actual, load(folder / "part.json"), f"archived worker {i}")
        parts.append(outcomes)
    joined = aggregate(table, parts, hybrid=True)
    with TemporaryDirectory() as tmp:
        target = Path(tmp)
        write_map(target, plan, reach)
        for name in ("observability.json", "observability.tsv"):
            equal(file_hash(target / name), file_hash(archive / name), name)
        report(target, archive, identifier, plan, table, previous, joined)
        equal(file_hash(target / "profile-results.json"), results_sha, "replayed original results")
        equal(file_hash(target / "summary.json"), summary_sha, "replayed original summary")
    return plan, manifest, before


def updated(folder, profile, version=None):
    row = load(folder / "receipt.json")
    if row["status"] != "ok":
        raise ValueError("Only successful applications can supply a new observation")
    logs = row.pop("logs")
    if logs != {p.name: file_hash(p) for p in folder.glob("*.log")}:
        raise ValueError("Raw output changed after original verification")
    # Reuse the trusted launcher's application normalization. Older launchers predate target-specific values.
    target = {"version": version} if "version" in signature(original_observations).parameters else {}
    runtime = (folder / "application.log").read_text()
    raw = {unit: (folder / (unit + ".log")).read_text() for unit in units(profile)}
    if profile in {"java-history", "retention-history"}:
        from compiler_profile_history import split
        raw.update({u: (folder / (u + ".log")).read_text() for u in ("initial", "clean")})
    # The retention history validates different dirty source sets for plugin and Full.
    response = original_observations(profile, runtime, raw, profile == "retention-history", **target)["values"]["application"]
    equal(response, row["values"]["application"], "application response")
    try:
        if profile in reviewed.PORTABLE_REPORTS and "REPORT.portable" not in row["values"]:
            raise ValueError("Archived launcher did not verify portable REPORT options")
        if profile in {"java-history", "retention-history"}:
            raw = split(raw)
        values = dict(application=response, **reviewed.emitted(profile, raw, version))
    except ValueError as failure:
        return dict(status="report_error", reason=str(failure))
    return dict(row, values=values)


def assess(root, profile, slot, before, original):
    def phase(role):
        return {v: updated(root / v / role, profile, v) for v in VERSIONS}

    marked = phase("marked")
    result = decide(before, slot, marked)
    if result["status"] != "repeat":
        return result
    if original == "survived":
        first = VERSIONS[0]
        observed = {k: [v, marked[first]["values"][k]] for k, v in before[first][0]["values"].items()
                    if v != marked[first]["values"][k]}
        return dict(status="needs_unmarked_confirmation", observed=observed)
    return decide(before, slot, marked, phase("plain"))


def recheck(archive, identifier, plan_id, results_sha, summary_sha):
    plan, manifest, before = verify(archive, identifier, plan_id, results_sha, summary_sha)
    profiles = set(manifest["profiles"]) - {"suite", "portable", "catalog", "js"}
    for profile in profiles:
        for v in VERSIONS:
            original, hits = before[profile][v]
            expected = dict(application=PROFILES[profile][-1], **reviewed.observations(profile))
            for role in ("control", "coverage", "restored"):
                row = updated(archive / "controls" / v / profile / role, profile, v)
                if row["status"] != "ok" or row["values"] != expected:
                    raise ValueError(f"Strengthened control failed on {v} {profile} {role}")
            before[profile][v] = dict(original, values=expected), hits
    changes, pending, overlap = [], {}, []
    unchanged, excluded = Counter(), Counter()
    count = manifest["options"]["shards"]
    for row in load(archive / "profile-results.json"):
        for profile, old in row["observations"].items():
            status = old["status"]
            if profile not in profiles or status not in {"survived", "value_change", "diagnostic_change"}:
                excluded[status] += 1
                continue
            root = part_folder(archive, row["shard"], count) / "attempts" / row["id"] / profile
            result = assess(root, profile, row["slot"], before[profile], status)
            if result == old:
                unchanged[status] += 1
                continue
            changes.append(dict(id=row["id"], profile=profile, original=old, reassessed=result,
                                original_credit=row["credit"]))
            if result["status"] == "needs_unmarked_confirmation":
                if row["credit"]:
                    overlap.append(row["id"])
                else:
                    pending.setdefault(profile, []).append(row["id"])
    return dict(purpose="public-report-recheck-no-score", bundle=identifier, plan=plan_id, compiler=plan["compiler"],
                original_results=results_sha, original_summary=summary_sha, observer=file_hash(OBSERVER),
                unchanged=dict(unchanged), outside_review=dict(excluded), changes=changes,
                already_observed=overlap, needs_new_trials=pending)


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
        raise ValueError("Keep the trusted checkout and fresh output separate from archived inputs")
    review = recheck(archive, args.id, args.plan_id, args.results_sha, args.summary_sha)
    out.parent.mkdir(parents=True, exist_ok=True)
    save(out, review)
    print(json.dumps({key: value for key, value in review.items() if key != "changes"}, indent=2))
    return int(any(row["original_credit"] and row["original_credit"]["profile"] == row["profile"]
                   for row in review["changes"]))


if __name__ == "__main__":
    raise SystemExit(main())
