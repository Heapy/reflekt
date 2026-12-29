"""Pin public performance archives to their jobs before replaying a Reflekt candidate."""
from datetime import datetime
import json
from pathlib import Path
import re
import stat
import subprocess
from tempfile import NamedTemporaryFile
from zipfile import ZipFile

from benchmark_inputs import ORIGINAL, raw_json
from replay import digest

REPO = "Heapy/reflekt"
GATE = "Require every measured budget after preserving the evidence"
KOTLIN = ("2.4.21", "2.5.0")
BUDGETS = ("all", "adapters", "focus", "generic", "misses", "handles",
           "cache-1", "cache-32", "cache-256", "cache-1024")
GATED = {"all": BUDGETS, "primary": ("all",),
         "cache": tuple(b for b in BUDGETS if b.startswith("cache-")),
         **{b: (b,) for b in BUDGETS[1:] if not b.startswith("cache-")}}
SUITES = ("all", "metadata", "memory", "memory-daemon", "dex", "jit", "matrix", "large", "comparison")
API = f"repos/{REPO}/actions"


def plan(suite, attempt):
    if suite == "dex":
        return "dex-pair", {f"API 26 and 36 · Kotlin {k}": [f"dex-pair-{k}"] for k in KOTLIN}
    if suite == "jit":
        return "jit-evidence", {"diagnose": [f"jit-evidence-{attempt}"]}
    if suite in ("matrix", "large"):
        return "performance-matrix", {"measure": [f"{suite}-standard"]}
    if suite == "comparison":
        return "benchmarks", {"measure": ["jmh-all-standard", "jmh-dispatch-standard", "scale-standard"]}
    if suite not in SUITES and suite not in GATED:
        raise ValueError(f"Unknown suite {suite}")
    return "performance-audit", {f"compare ({key})": [f"budgets-{key}-standard"]
                                 for key in GATED.get(suite, (suite,))}


def _parse_runs(args, allowed):
    selected = {}
    for arg in args:
        suite, _, run = arg.partition("=")
        if (suite not in allowed or suite in selected or not re.fullmatch("[1-9][0-9]*", run)
                or int(run) in selected.values()):
            raise ValueError(f"Expected a distinct suite and positive run ID, got {arg}")
        selected[suite] = int(run)
    return selected


def select(args, *, partial=False):
    selected = _parse_runs(args, (*SUITES, "primary"))
    if "primary" in selected and "all" in selected:
        raise ValueError("Use --repeat-primary for an independent primary comparison")
    if not selected or (not partial and set(selected) != set(SUITES)):
        raise ValueError(f"Missing runs for {sorted(set(SUITES) - set(selected))}")
    return selected


def repetitions(selected, args):
    """Match independent dispatches to the original jobs without replacing or duplicating any workload."""
    remaining = {job for suite in ("all", "primary") if suite in selected for job in GATED[suite]}
    repeats = _parse_runs(args, GATED)
    for suite, run in repeats.items():
        if run in selected.values() or not remaining.issuperset(GATED[suite]):
            raise ValueError(f"Expected an independent repeat of previously measured jobs, got {suite}={run}")
        remaining.difference_update(GATED[suite])
    return repeats


def timestamp(value):
    return datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ")


def inspect_job(job, suite, run):
    if (job["status"] != "completed" or not job["runner_name"] or job["run_id"] != run["id"]
            or job["head_sha"] != run["head_sha"] or not 1 <= job["run_attempt"] <= run["run_attempt"]
            or job["conclusion"] not in ("success", "failure")):
        raise ValueError("Incomplete or unrelated measurement job")
    steps = job["steps"]
    uploads = [i for i, step in enumerate(steps)
               if "actions/upload-artifact@" in step["name"] and step["conclusion"] == "success"]
    failures = [step["name"] for step in steps if step["conclusion"] not in ("success", "skipped")]
    passed = job["conclusion"] == "success"
    if not uploads or failures != ([] if passed else [GATE]):
        raise ValueError("Measurement or artifact upload failed")
    if suite in GATED:
        gates = [i for i, step in enumerate(steps) if step["name"] == GATE]
        if len(gates) != 1 or gates[0] <= max(uploads) or steps[gates[0]]["conclusion"] != job["conclusion"]:
            raise ValueError("Expected the strict budget gate after the completed upload")
    elif not passed:
        raise ValueError(f"{suite} must have succeeded")


def validate(receipt, suite, run_id, after):
    """Require each failure to come from a budget gate after its own successful upload."""
    run, jobs, artifacts = (receipt[name] for name in ("run", "jobs", "artifacts"))
    repo = run["repository"]
    workflow, expected = plan(suite, run["run_attempt"])
    if (not re.fullmatch("[a-f0-9]{40}", after) or after == ORIGINAL or run["head_sha"] != after
            or run["id"] != run_id or run["status"] != "completed" or run["conclusion"] not in ("success", "failure")
            or run["event"] != "workflow_dispatch" or run["head_branch"] != "master"
            or run["path"] != f".github/workflows/{workflow}.yml" or repo["full_name"] != REPO
            or run["head_repository"]["full_name"] != REPO or repo["id"] != run["head_repository"]["id"]
            or len({job["id"] for job in jobs}) != len(expected)
            or (run["conclusion"] == "success") != all(j["conclusion"] == "success" for j in jobs)
            or sorted(job["name"] for job in jobs) != sorted(expected)):
        raise ValueError(f"Expected completed {suite} measurements for {REPO}@{after}")
    names = [name for outputs in expected.values() for name in outputs]
    if (sorted(a["name"] for a in artifacts) != sorted(names)
            or len({a["id"] for a in artifacts}) != len(names)):
        raise ValueError(f"Expected exactly {names}")
    scopes = {f"compare ({scope})": scope for scope in GATED.get(suite, ())}
    results = []
    for job in jobs:
        inspect_job(job, suite, run)
        for name in expected[job["name"]]:
            item, = (a for a in artifacts if a["name"] == name)
            ref = item["workflow_run"]
            if (ref["id"] != run_id or ref["head_sha"] != after or ref["head_branch"] != "master"
                    or ref["head_repository_id"] != repo["id"] or ref["repository_id"] != repo["id"]
                    or item["expired"] is not False or type(item["id"]) is not int or item["id"] <= 0
                    or not re.fullmatch("sha256:[0-9a-f]{64}", item["digest"]) or item["size_in_bytes"] <= 0
                    or not timestamp(job["started_at"]) <= timestamp(item["created_at"]) <= timestamp(job["completed_at"])):
                raise ValueError(f"Wrong or unverifiable CI archive for {name}")
            results.append(dict(name=name, id=item["id"], digest=item["digest"], size_in_bytes=item["size_in_bytes"],
                                job=job["id"], runner=job["runner_name"]))
            if suite in GATED:
                results[-1].update(scope=scopes[job["name"]], gatePassed=job["conclusion"] == "success")
    passed = run["conclusion"] == "success" if suite in GATED else None
    return dict(run=run_id, attempt=run["run_attempt"], gatePassed=passed, artifacts=results)


def check_zip(path, meta):
    if (path.is_symlink() or path.stat().st_size != meta["size_in_bytes"] or
            "sha256:" + digest(path) != meta["digest"]):
        raise ValueError(f"Archive differs from GitHub Actions artifact {meta['id']}")


def unpack(path, destination, meta):
    check_zip(path, meta)
    if destination.exists() or destination.is_symlink():
        raise ValueError(f"Expected a new replay directory for {path.name}")
    with ZipFile(path) as archive:
        seen = set()
        for entry in archive.infolist():
            member = Path(entry.filename)
            if (not member.parts or member.is_absolute() or ".." in member.parts or "\\" in entry.filename
                    or member in seen or stat.S_ISLNK(entry.external_attr >> 16)):
                raise ValueError(f"Invalid or duplicate archive member {member}")
            seen.add(member)
        archive.extractall(destination)


def github(endpoint):
    return json.loads(subprocess.check_output(["gh", "api", f"{API}/{endpoint}"]))


def acquire(folder, suite, run_id, after):
    """Reuse a local ZIP only if its digest and size still match GitHub's receipt."""
    root = f"runs/{run_id}"
    proof = dict(run=github(root), jobs=github(f"{root}/jobs?per_page=100")["jobs"],
                 artifacts=github(f"{root}/artifacts?per_page=100")["artifacts"])
    stamp = validate(proof, suite, run_id, after)
    folder.mkdir(parents=True, exist_ok=True)
    for artifact in stamp["artifacts"]:
        target = folder / (artifact["name"] + ".zip")
        if target.exists():
            check_zip(target, artifact)
        else:
            api = f"{API}/artifacts/{artifact['id']}/zip"
            with NamedTemporaryFile(dir=folder) as temp:
                subprocess.run(["gh", "api", api], stdout=temp, check=True)
                check_zip(Path(temp.name), artifact)
                target.hardlink_to(temp.name)
    (folder / "receipt.json").write_text(json.dumps(proof, indent=2) + "\n")


def restore(folder, target, suite, run_id, after):
    stamp = validate(raw_json(folder / "receipt.json"), suite, run_id, after)
    for artifact in stamp["artifacts"]:
        name = artifact["name"]
        unpack(folder / (name + ".zip"), target / name, artifact)
    return stamp
