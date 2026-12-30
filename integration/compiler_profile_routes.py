"""Plan alternative inputs for the current compiler independently of historical census scores."""
from collections import Counter
import json

from compiler_profile_hybrid import plan_inputs
from compiler_profile_history import NAMES as HISTORIES
from compiler_profile_inputs import PROFILE_NAMES, units
from compiler_mutation.evidence import combine, minimum_kills, target_kills, score
from compiler_mutation.plan import VERSIONS, digest, file_hash
from compiler_observability import map_sites


def history(folder, expected_plan, expected_results, expected_summary):
    """Require independent trusted pins for the plan, raw results and archived metadata."""
    plan = json.loads((folder / "plan.json").read_text())
    path = folder / "results.json"
    if (digest(plan) != expected_plan or file_hash(path) != expected_results
            or file_hash(folder / "summary.json") != expected_summary):
        raise ValueError("Historical plan or results differ from the requested census")
    keys = plan["selected"]
    rows = json.loads(path.read_text())
    summary = json.loads((folder / "summary.json").read_text())
    if (plan["population"] != "full" or plan["versions"] != list(VERSIONS) or len(set(keys)) != len(keys)
            or keys != sorted(s["id"] for s in plan["sites"] if s["scope"] == "body")
            or keys != [item["id"] for item in rows]
            or any(combine(item["versions"]) != item["status"] for item in rows)
            or summary["plan"] != expected_plan or digest(score(rows, len(keys))) != digest(summary["result"])):
        raise ValueError("Incomplete, reordered or inconsistent historical census")
    return {item["id"]: item["status"] for item in rows}


# An ID match across revisions only sets pilot priority. It never replaces a current observation.
PRIORITY = (None, "uncovered", "survived", "compiler_error", "version_disagreement", "application_error",
            "report_error", "verified_exception", "unstable", "timed_out", "harness_error", "killed")


def passes(profile):
    # JVM phases compile into the same output directory. JS adds a separate linking invocation.
    if profile == "suite":
        return 1
    # Each incremental edit enters K2 twice in the same process.
    return len(units(profile)) + int(profile == "js" or profile in HISTORIES)


def weight(row):
    return sum(passes(name) for name in row["planned"])


def route(plan, reach, previous, profiles, *, shards, max_sites=None, per_site=None, hybrid=None, pilot_sites=None,
          pilot=None):
    if (not profiles or len(set(profiles)) != len(profiles) or set(profiles) != set(reach)
            or set(profiles) - PROFILE_NAMES):
        raise ValueError("Every requested profile needs exactly one control map")
    if pilot is not None:
        if any(value is not None for value in (max_sites, pilot_sites, per_site, hybrid)):
            raise ValueError("A ceiling pilot must exercise every available pair on its selected sites")
        hybrid = pilot
    if "suite" in profiles and hybrid is None:
        raise ValueError("The multi-probe input requires a hybrid plan")
    if hybrid is not None and per_site is not None:
        raise ValueError("Choose the hybrid budget or the audit cap")
    for value in (shards, max_sites, per_site, hybrid):
        if value is not None and (type(value) is not int or value < 1):
            raise ValueError("Shard and pilot limits must be positive integers")
    table = map_sites(plan, reach)
    for slot, row in enumerate(table):
        row.update(slot=slot, previous=previous.get(row["id"]), planned=[], shard=None)
    # Rare paths come first inside a priority group. The hybrid plan uses current coverage.
    candidates = sorted((row for row in table if row["paired"]),
                        key=lambda r: (PRIORITY.index(r["previous"]), len(r["paired"]), r["id"]))[:max_sites]
    if pilot is not None:
        # Count every paired input before hybrid selection. Each needs at least one K2 invocation per version.
        candidates = [row for row in candidates if sum(map(passes, row["paired"])) <= pilot]
    if pilot_sites is not None:
        selected = set(pilot_sites)
        if (max_sites is not None or not selected or len(selected) != len(pilot_sites)
                or selected - {row["id"] for row in candidates}):
            raise ValueError("A targeted pilot needs distinct, currently reached body IDs")
        candidates = [row for row in candidates if row["id"] in selected]
    if shards is None or shards > len(candidates):
        raise ValueError(f"Expected at most {len(candidates)} nonempty shards")
    if hybrid:
        plan_inputs(candidates, profiles, hybrid, table)
        if pilot is not None and any(sorted(r["planned"]) != sorted(r["paired"]) for r in candidates):
            raise ValueError("A ceiling pilot must schedule every pair on each selected site")
    else:
        for row in candidates:
            row["planned"] = [name for name in profiles if name in row["paired"]][:per_site]
    loads = [0] * shards
    for row in sorted(candidates, key=weight, reverse=True):
        worker = min(range(shards), key=loads.__getitem__)
        row["shard"] = worker
        loads[worker] += weight(row)
    return table


def summarize(table, previous):
    current = {row["id"] for row in table}
    marked = len(VERSIONS) * sum(map(weight, table))
    distribution = Counter()
    for row in table:
        if row["planned"]:
            distribution[str(row["shard"])] += len(VERSIONS) * weight(row)
    historical = score([dict(status=v) for v in previous.values()], len(previous)) if previous else None
    return dict(current=len(table), historical=historical, minimum=minimum_kills(len(table)), target=target_kills(len(table)),
                paired_sites=sum(bool(row["paired"]) for row in table),
                possible_if_all_survive=sum(bool(set(row["paired"]) - set(row["planned"])) for row in table),
                new=sorted(current - previous.keys()) if previous else None,
                removed=sorted(previous.keys() - current) if previous else None,
                available_pairs=sum(len(row["paired"]) for row in table),
                planned_pairs=sum(len(row["planned"]) for row in table),
                planned_sites=sum(bool(row["planned"]) for row in table),
                marked_compilers=marked, max_repeated_compilers=marked, marked_by_shard=distribution)
