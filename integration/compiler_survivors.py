"""Group uncredited hybrid sites after raw replay. Artifact changes are triage hints only."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
from functools import lru_cache
from hashlib import sha256
import json
from pathlib import Path
import sys
from zipfile import ZipFile

# Use the trusted dispatch revision's verifier and grading rules, including its fixture contracts.
if __name__ == "__main__":
    sys.path.insert(0, str(Path.cwd() / "integration"))

from compiler_campaign import part_folder
from compiler_mutation import evidence
from compiler_mutation.evidence import save
from compiler_mutation.plan import ROOT, VERSIONS, digest, file_hash
from compiler_mutation.runner import normalize
from compiler_profile_diagnostics import check_report
from compiler_profile_grade import BLOCKING, NO_PAIR
from compiler_profile_inputs import units
from decision_trace import TOTAL
from mode_diagnostics import diagnostics
from recheck_compiler_profiles import verify


def fingerprint(folder, profile):
    receipt = json.loads((folder / "receipt.json").read_bytes())
    return receipt["classes" if profile == "suite" else "artifact"]


def artifact_changes(archive, shards, row, profile):
    base = part_folder(archive, row["shard"], shards) / "attempts" / row["id"] / profile
    return [v for v in VERSIONS if fingerprint(base / v / "marked", profile) !=
            fingerprint(archive / "controls" / v / profile / "control", profile)]


def entries(folder, expected):
    """Reconstruct the previously verified file map, including resources, without extracting ZIPs."""
    bundle = folder / "classes.zip"
    if bundle.is_file():
        with ZipFile(bundle) as archive:
            files = {f.filename: sha256(archive.read(f)).hexdigest() for f in archive.infolist()}
            if len(files) != len(archive.infolist()):
                raise ValueError(f"Duplicate entries in {bundle}")
    else:
        root = folder / "classes"
        files = {p.relative_to(root).as_posix(): file_hash(p) for p in root.rglob("*") if p.is_file()}
    if not files or digest(files) != expected:
        raise ValueError(f"Unexpected output in {folder}")
    return files


def output_kind(path, profile):
    filename = path.rsplit("/", 1)[-1]
    if not filename.endswith(".class"):
        return "resource"
    if filename.startswith("ReflektIndex_"):
        return "index"
    if filename.startswith("ReflektAnnotation"):
        return "annotation"
    if profile == "suite":
        sources = ("Program", "Observe", "Model", "Catalog")
    elif profile in {"java-history", "retention-history", "header-history"}:
        sources = ("Query", "Canary")
    else:
        sources = units(profile)
    owner = filename.removesuffix(".class").partition("$")[0]
    return "facade" if owner in {name + "Kt" for name in sources} else "other_class"


def output_reader(archive, shards):
    # Distinct mutations often emit byte-identical classes. Raw replay already checked every receipt.
    cache = {}

    def files(path, key):
        if key not in cache:
            cache[key] = entries(path, key)
        return cache[key]

    def read(row, targets, reports):
        if not any(targets.values()):
            return [], None
        kinds = set()
        paired = {}
        base = part_folder(archive, row["shard"], shards) / "attempts" / row["id"]
        for name, versions in targets.items():
            hashes = {}
            for v in versions:
                control = archive / "controls" / v / name / "control"
                marked = base / name / v / "marked"
                hashes[v] = fingerprint(marked, name)
                before = files(control, fingerprint(control, name))
                after = files(marked, hashes[v])
                kinds.update(output_kind(p, name) for p in before.keys() | after.keys() if before.get(p) != after.get(p))
            if set(hashes) == set(VERSIONS):
                paired[name] = [hashes, reports.get(name, {})]
        # Compare only these paired changes. Other inputs can still distinguish members of a group.
        return sorted(kinds), digest(paired) if paired else None
    return read


def report_fields(folder, *, check=False):
    """Compare public summaries and messages only, after the original launcher's raw checks."""
    fields = defaultdict(Counter)
    for path in folder.glob("*.log"):
        if path.name.startswith("application"):
            continue
        log = normalize(path.read_text())
        summaries = [m.groups() for line in log.splitlines() if (m := TOTAL.search(line.rstrip()))]
        if not summaries:
            continue
        if check:
            check_report(log)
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
        failed = row["observations"][profile]["status"] == "application_error"
        result = {}
        for version in VERSIONS:
            before = cached(archive / "controls" / version / profile / "control")
            after = report_fields(trial / version / "marked", check=failed)
            if failed and summaries(before) != summaries(after):
                raise ValueError("Unexpected or missing summary on a failed application")
            result[version] = report_changes(before, after)
        return result

    def summaries(fields):
        return Counter(unit for unit, _ in fields.get("calls", Counter()).elements())

    return changes


def report_hint(changes):
    if not any(changes.values()):
        return None
    first, second = (changes[v] for v in VERSIONS)
    if first != second:
        return "target_difference"
    return "calls_or_warnings" if {"calls", "warnings"} & first.keys() else "breakdown_only"


def failed_targets(trials):
    """Keep the original per-K2 status, phase and failure cause. Never infer credit from a target alone."""
    details = {}
    for profile, trial in trials.items():
        if trial["status"] == "survived" or "versions" not in trial:
            continue
        targets = trial["versions"]
        if set(targets) != set(VERSIONS):
            raise ValueError(f"Incomplete target outcomes for {profile}")
        details[profile] = {
            version: {k: v for k, v in targets[version].items()
                      if k in {"status", "exit", "unit", "phase", "failure", "reason", "repeat"}}
            for version in VERSIONS
        }
    return details


def classify(row, changes, reports=None):
    """Keep mixed outcomes visible. A clean run can accompany errors on other inputs."""
    statuses = {name: result["status"] for name, result in row["observations"].items()}
    modified = {name: changes(row, name) for name, state in statuses.items() if state == "survived"}
    deltas, incomplete = {}, {}
    if reports:
        for name in modified:
            difference = reports(row, name)
            hint = report_hint(difference)
            if hint:
                deltas[name] = dict(hint=hint, changes=difference)
        # A failed application cannot witness even a valid public difference. Find narrower inputs
        # where the same source operation can finish successfully, e.g. with the fallback installed.
        for name, state in statuses.items():
            if state != "application_error":
                continue
            try:
                difference = reports(row, name)
            except ValueError:
                incomplete[name] = dict(hint="unverified_report")
                continue
            hint = report_hint(difference)
            if hint:
                incomplete[name] = dict(hint=hint, changes=difference)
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
                report_deltas=deltas, failed_application_reports=incomplete,
                failed_targets=failed_targets(row["observations"]))


def summarize(plan, ledger, changes, reports=None, outputs=None):
    sites = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}
    if sorted(sites) != plan["selected"] or plan["selected"] != [row["id"] for row in ledger]:
        raise ValueError("Expected the complete replayed body inventory")
    groups = {key: defaultdict(Counter) for key in ("area", "file", "method", "operation")}
    rows = []
    for row in ledger:
        if row["credit"]:
            continue
        entry = classify(row, changes, reports)
        entry["outputs"], entry["paired_output"] = (
            outputs(row, entry["changed_targets"], entry["report_deltas"]) if outputs else ([], None)
        )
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
    sizes = Counter(r["paired_output"] for r in rows if r["paired_output"])
    disagreements = Counter()
    for row in rows:
        for profile, targets in row["failed_targets"].items():
            if row["trials"][profile] == "version_disagreement":
                disagreements[tuple(targets[v]["status"] for v in VERSIONS)] += 1
    # A later witness may resolve a site without resolving an earlier worker failure.
    blocked = [dict(id=row["id"], profile=p, status=t["status"], credited=bool(row["credit"]))
               for row in ledger for p, t in row["observations"].items() if t["status"] in BLOCKING]
    # The dispatch checkout owns the policy. Older campaigns had one mandatory threshold.
    limits = (evidence.requirements(len(sites)) if hasattr(evidence, "requirements")
              else dict(minimum=evidence.minimum_kills(len(sites))))
    return dict(purpose="survivor-triage-no-score", denominator=len(sites), **limits,
                blocking_trials=blocked,
                disagreements=[dict(targets=dict(zip(VERSIONS, pair, strict=True)), trials=count)
                               for pair, count in sorted(disagreements.items())],
                paired_output_groups=len(sizes), paired_output_sizes=Counter(sizes.values()),
                uncredited=len(rows), availability=states, paired=reached,
                frozen_ceiling=reached - states["exhausted"], clean_only_ceiling=reached - clean,
                remaining_pairs=sum(len(r["remaining"]) for r in rows),
                outcomes=Counter(s for r in rows for s in r["outcomes"]),
                trials=Counter(s for r in rows for s in r["trials"].values()),
                output_kinds=Counter("+".join(r["outputs"]) for r in rows if r["outputs"]),
                report_hints=Counter(hint for r in rows
                                     for hint in sorted({d["hint"] for d in r["report_deltas"].values()})),
                failed_application_hints=Counter(hint for r in rows
                                                 for hint in {d["hint"] for d in r["failed_application_reports"].values()}),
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
                       report_reader(archive, shards), output_reader(archive, shards))
    result.update(bundle=args.id, plan=args.plan_id, results=args.results_sha, summary=args.summary_sha)
    out.parent.mkdir(parents=True, exist_ok=True)
    save(out, result)
    print(json.dumps({k: v for k, v in result.items() if k not in {"sites", "groups"}}, indent=2))


if __name__ == "__main__":
    main()
