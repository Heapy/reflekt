"""Verify a frozen hybrid schedule before results are available. No trials or credit."""
from collections import Counter
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory


def verify(folder, bundle, plan_id):
    # All imports in the isolated process come from the trusted dispatch checkout.
    import compiler_profile_control as control
    from compiler_mutation.plan import ROOT, digest, file_hash
    from compiler_mutation.sources import source_tables

    request = control.load(folder / "manifest.json")
    options = request["options"]
    limits = ("pilot", "pilot_sites", "max_sites", "per_site")
    if (digest(request) != bundle or request["schema"] != 1 or request["purpose"] != "current-hybrid"
            or request["original"] is not None or (folder / "original").exists()
            or options.get("hybrid") is None or any(options.get(k) is not None for k in limits)):
        raise ValueError("Expected the pinned, fresh full hybrid control bundle")
    profiles = request["profiles"]
    if not control.REQUIRED.issubset(profiles) or "js" in profiles or request["js"] is not None:
        raise ValueError("Expected all JVM controls")
    control.equal(request["launcher"], control.sources(), "dispatch checkout")
    plan, count, _, _ = control.shards.restore(folder / "compiler", request["compiler"])
    if digest(plan) != plan_id or count != options["shards"] or plan["population"] != "full":
        raise ValueError("Different head plan or shard count")
    for path, expected in plan["inputs"].items():
        source = (ROOT / path).resolve()
        if not source.is_relative_to(ROOT) or file_hash(source) != expected:
            raise ValueError(f"Different source for the archived compiler: {path}")
    base = folder / "controls"
    control.equal(control.artifact(base), request["controls"], "control artifacts")
    _, reach = control.controls(base, profiles, len(plan["selected"]))
    routes = control.route(plan, reach, {}, profiles, **options)
    if any(bool(row["paired"]) != bool(row["planned"]) for row in routes):
        raise ValueError("Expected a schedule covering every paired site")
    control.equal(digest(routes), request["routes"], "paired route selection")
    control.equal(routes, control.load(folder / "routes.json"), "saved routes")
    control.equal(control.summarize(routes, {}), control.load(folder / "budget.json"), "job budget")
    with TemporaryDirectory() as temp:
        work = Path(temp)
        control.write_map(work, plan, reach)
        for name in ("observability.json", "observability.tsv", *(key + ".tsv" for key in source_tables(plan))):
            control.shards.checked(folder / name, file_hash(work / name))


def load_dispatch(plan_id, checkout, archive, bundle):
    from compiler_mutation.plan import digest

    root, folder = Path(checkout).resolve(strict=True), Path(archive).resolve(strict=True)
    if root.is_relative_to(folder) or not (root / "integration/compiler_profile_control.py").is_file():
        raise ValueError("Expected a separate trusted dispatcher checkout")
    subprocess.run([sys.executable, "-I", "-B", Path(__file__).resolve(), folder, bundle, plan_id],
                   cwd=root, check=True)
    request = json.loads((folder / "manifest.json").read_bytes())
    routes = json.loads((folder / "routes.json").read_bytes())
    if digest(request) != bundle or digest(routes) != request["routes"]:
        raise ValueError("Control selection changed after replay")
    return set(request["profiles"]), routes


def scheduled_witnesses(checks, routes):
    """Report each unchanged position once, even when several earlier inputs detected it."""
    table = {row["id"]: row for row in routes}
    counts = Counter()
    missing = []
    for check in checks:
        row = table[check["head"]]
        previous = set(check["previous"])
        if previous.intersection(row["planned"]):
            counts["scheduled"] += 1
            continue
        paired = sorted(previous.intersection(row["paired"]))
        state = "omitted" if paired else "unavailable"
        counts[state] += 1
        missing.append(dict(base=check["base"], head=row["id"], state=state, previous=sorted(previous),
                            paired=paired, planned=row["planned"]))
    return dict(counts=counts, missing=missing)


if __name__ == "__main__":
    archive = Path(sys.argv[1]).resolve(strict=True)
    if Path.cwd().is_relative_to(archive):
        raise ValueError("Never load the verifier from a control bundle")
    sys.path.insert(0, str(Path.cwd() / "integration"))
    verify(archive, *sys.argv[2:])
