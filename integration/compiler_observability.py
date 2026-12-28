"""Report reachability separately from observed behavior and mutation scores."""
from collections import defaultdict
import csv

from compiler_mutation.evidence import controls, execute, save
from compiler_mutation.plan import VERSIONS, digest, write_source_tables
from compiler_mutation.runner import prepare_inputs


def suite_coverage(out, plan, paths, jar, payload, work):
    prepared = prepare_inputs(paths, work)
    variant = work / "variant.jar"
    result = {}
    for version, cp in prepared.items():
        folder = out / version / "suite"
        payload.write(version, variant)
        for tag, plugin in (("oracle", None), ("control", jar), ("coverage", variant)):
            execute(cp, folder / tag, plugin, 120)
        _, reached = controls(folder, len(plan["selected"]))
        result[version] = reached
    return result


def source_locations(site):
    if set(site["targets"]) != set(VERSIONS):
        raise ValueError(f"Missing target location for {site['id']}")
    return sorted({f"{t['path']}:{t['line']}" for t in site["targets"].values()})


def map_sites(plan, reach):
    """The same profile must visit a site in both versions to form a candidate pair."""
    selected = plan["selected"]
    sites = {s["id"]: s for s in plan["sites"] if s["scope"] == "body"}
    if plan["population"] != "full" or sorted(sites) != selected or not sites or not reach:
        raise ValueError("A full population and at least one profile are required")
    indexed = defaultdict(lambda: {v: set() for v in VERSIONS})
    for name, per_version in reach.items():
        if set(per_version) != set(VERSIONS):
            raise ValueError(f"Missing target for {name}")
        for version, hits in per_version.items():
            if not hits or len(hits) != len(set(hits)):
                raise ValueError(f"Empty or repeated markers for {name} on {version}")
            for index in hits:
                if type(index) is not int or not 0 <= index < len(selected):
                    raise ValueError(f"Out-of-range marker for {name} on {version}")
                indexed[index][version].add(name)
    rows = []
    for index, key in enumerate(selected):
        site = sites[key]
        targets = indexed[index]
        paired = set.intersection(*targets.values())
        rows.append(dict(id=key, source=source_locations(site), method=site["method"], operation=site["operation"],
                         profiles={v: sorted(group) for v, group in targets.items()}, paired=sorted(paired)))
    return rows


def write_map(out, plan, reach):
    rows = map_sites(plan, reach)
    write_source_tables(out, plan)
    with (out / "observability.tsv").open("w", newline="") as stream:
        writer = csv.writer(stream, delimiter="\t")
        writer.writerow(["id", "source", "method", "operation", *VERSIONS, "paired"])
        for row in rows:
            writer.writerow([row["id"], ", ".join(row["source"]), row["method"], row["operation"],
                             *(",".join(row["profiles"][v]) for v in VERSIONS), ",".join(row["paired"])])
    summary = dict(purpose="reachability-only", compiler=plan["compiler"], plan=digest(plan),
                   total=len(rows), paired=sum(bool(row["paired"]) for row in rows),
                   cross_profile_only=sum(all(row["profiles"].values()) and not row["paired"] for row in rows),
                   by_profile={name: sum(name in row["paired"] for row in rows) for name in reach},
                   possible_trials=len(rows) * len(reach) * len(VERSIONS),
                   reached_trials=sum(len(group) for row in rows for group in row["profiles"].values()))
    save(out / "observability.json", summary)
    return summary
