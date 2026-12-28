"""Replay the original multi-probe program as an additional fresh input on this compiler."""
import json
import shutil

from compiler_mutation import evidence
from compiler_mutation.plan import VERSIONS, digest
from compiler_mutation.runner import SOURCES, artifact, normalize, prepare_inputs
from compiler_profile_evidence import archive_digest, compact, host_failure
from decision_trace import CoverageMismatch, read_trace


def controls(root, count, build=None):
    """Reuse the original Full/Reflekt/marker controls, adding an independent restored run."""
    before, reached = {}, {}
    if build:
        paths, jar, coverage, instrumented = build
        inputs = prepare_inputs(paths, root)
    for version in VERSIONS:
        target = root / version / "suite"
        if build:
            coverage.write(version, instrumented)
        for label in ("oracle", "control", "coverage", "restored"):
            folder = target / label
            if build:
                plugin = {"oracle": None, "coverage": instrumented}.get(label, jar)
                evidence.execute(inputs[version], folder, plugin, 90, keep=True)
                if label != "control":
                    compact(folder)
            if read(folder, label)["status"] != "ok":
                raise ValueError(f"Invalid fresh suite control {folder}")
        if read(target / "control", "control") != read(target / "restored", "restored"):
            raise ValueError("Restored multi-probe program differs from its clean control")
        before[version] = evidence.controls(target, count)
        reached[version] = before[version][1]
    return before, reached


def record(cp, version, root, work, folder, plugin, scenario):
    reference = work / f"reference-{version}"
    # run_program creates a service file. Leave the authenticated dispatcher bundle untouched.
    if scenario and not reference.exists():
        shutil.copytree(root / version / "suite/control/classes", reference / "classes")
    inputs = dict(cp, extra=root / "IndexedBag.kt", library=str(root / f"library-{version}.jar"))
    evidence.execute(inputs, folder, plugin, 90, scenario=scenario, reference=reference, keep=True)
    compact(folder)


def read(folder, role, slot=None):
    receipt = json.loads((folder / "receipt.json").read_text())
    for key in ("compile", "application", "mutated", "control"):
        if receipt.get(key) is not None and type(receipt[key]) is not int:
            raise ValueError(f"Invalid suite exit code {key}")
    if "classes" in receipt:
        archive, classes = folder / "classes.zip", folder / "classes"
        if archive.is_file() == classes.is_dir():
            raise ValueError(f"Missing or ambiguous suite output in {folder}")
        actual = archive_digest(archive) if archive.is_file() else artifact(classes)
        if actual != receipt["classes"]:
            raise ValueError(f"Compiled suite bytes differ from receipt in {folder}")
    result = evidence.read(folder, role, slot)
    if result["status"] in ("compiler_error", "application_error"):
        code = receipt["compile"] or receipt["application"] or 0
        return host_failure(folder, dict(result, exit=code))
    if result["status"] == "ok" and role != "oracle" and result["java"] != evidence.JAVA:
        # A diagnostic for a different Java method is not a change to the user-written call.
        log = normalize((folder / "compiler.log").read_text())
        try:
            decisions = read_trace(log)
        except CoverageMismatch as mismatch:
            decisions = mismatch.rows
        lines = SOURCES[-1].read_text().splitlines()
        tokens = {"getDeclaredMethod": ".getDeclaredMethod(", "getName": ".name"}
        for row in decisions:
            name = row.operation.split("|")[4]
            if row.file == "Program.kt" and name in tokens and (
                    not 1 <= row.line <= len(lines) or row.column < 2 or
                    not lines[row.line - 1][row.column - 2:].startswith(tokens[name])):
                return dict(status="report_error", reason="Unexpected Java report location")
    return result


def eligible(before, trial):
    if trial["status"] != "ok":
        return {}
    errors = {name.split("/")[0] for name in evidence.exceptions(trial["samples"])}
    result = {}
    for key, (kind, _) in evidence.candidates(before, trial).items():
        if kind == "killed" and key.split("/")[0] not in errors:
            result[key] = [evidence.observations(row)[key] for row in (before, trial)]
    return result


def decide(before, slot, marked, plain=None):
    """Require the same named change on both versions, then replay its two arms in fresh JVMs."""
    if any(set(data) != set(VERSIONS) for data in (before, marked, plain if plain is not None else marked)):
        raise ValueError("Both K2 versions are required for the fresh suite")
    candidates, states = {}, {}
    for v in VERSIONS:
        control, hits = before[v]
        trial = marked[v]
        if slot not in hits or (trial["status"] == "ok" and trial["hits"] != [slot]):
            trial = dict(status="harness_error", reason="Unexpected suite marker")
        candidates[v] = eligible(control, trial)
        if trial["status"] != "ok":
            states[v] = trial
        elif candidates[v]:
            states[v] = dict(status="unconfirmed", changes=candidates[v])
        elif errors := evidence.exceptions(trial["samples"]):
            states[v] = dict(status="application_error", exceptions=errors)
        else:
            states[v] = dict(status="survived")
    left, right = candidates.values()
    key = next((name for name, pair in left.items() if right.get(name) == pair), None)
    if key is not None:
        if plain is None:
            return dict(status="repeat", scenario=None if key.startswith("REPORT.") else key.split("/")[0])
        states = {v: evidence.classify(before[v][0], marked[v], plain[v], witness=key) for v in VERSIONS}
    elif plain is not None:
        raise ValueError("Unplanned suite repeat")
    statuses = {trial["status"] for trial in states.values()}
    for error in ("harness_error", "unstable", "timed_out"):
        if error in statuses:
            return dict(status=error, versions=states)
    if statuses == {"killed"}:
        first, second = states.values()
        if digest(first["witnesses"]) != digest(second["witnesses"]):
            raise ValueError("Suite repeats do not share the selected response")
        result = dict(status="diagnostic_change" if key.startswith("REPORT.") else "value_change",
                      witnesses=first["witnesses"])
        if any("exceptions" in trial for trial in states.values()):
            result["versions"] = states
        return result
    status = next(iter(statuses)) if len(statuses) == 1 and "unconfirmed" not in statuses else "version_disagreement"
    return dict(status=status, versions=states)
