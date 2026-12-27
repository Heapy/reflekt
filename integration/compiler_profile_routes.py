"""Plan alternative inputs for the current compiler independently of historical census scores."""
from collections import Counter
import json

from compiler_audit import PROFILES
from compiler_mutation.evidence import combine, score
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
    # hidden reads the previously compiled Owner. JS has separate KLIB and linking invocations.
    return 2 if profile in ("hidden", "js") else 1


def weight(row):
    return sum(passes(name) for name in row["planned"])


def route(plan, reach, previous, profiles, *, shards, max_sites=None, per_site=None):
    if (not profiles or len(set(profiles)) != len(profiles) or set(profiles) != set(reach)
            or set(profiles) - PROFILES.keys()):
        raise ValueError("Every requested profile needs exactly one control map")
    for value in (shards, max_sites, per_site):
        if value is not None and (type(value) is not int or value < 1):
            raise ValueError("Shard and pilot limits must be positive integers")
    table = map_sites(plan, reach)
    for slot, row in enumerate(table):
        row.update(slot=slot, previous=previous.get(row["id"]), planned=[], shard=None)
    # Rare paths come first within a priority group. All simultaneous alternatives follow CLI order.
    candidates = sorted((row for row in table if row["paired"]),
                        key=lambda r: (PRIORITY.index(r["previous"]), len(r["paired"]), r["id"]))[:max_sites]
    if shards is None or shards > len(candidates):
        raise ValueError(f"Expected at most {len(candidates)} nonempty shards")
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
    return dict(current=len(table), historical=score([dict(status=v) for v in previous.values()], len(previous)),
                new=sorted(current - previous.keys()), removed=sorted(previous.keys() - current),
                available_pairs=sum(len(row["paired"]) for row in table),
                planned_pairs=sum(len(row["planned"]) for row in table),
                planned_sites=sum(bool(row["planned"]) for row in table),
                marked_compilers=marked, max_repeated_compilers=marked, marked_by_shard=distribution)
