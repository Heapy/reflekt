"""Cross-check isolated replications without editing, merging or scoring the census."""
import json
from pathlib import Path
import re
from tempfile import TemporaryDirectory

from compiler_campaign import build_plan, inputs, part_folder
from compiler_mutation.evidence import read
from compiler_mutation.plan import VERSIONS, digest, file_hash, java_tools, write_selection
from compiler_mutation.runner import MARKER, SOURCES, artifact, samples
from compiler_replica import CASES, check_replica
from compiler_replica_cases import DIAGNOSTICS, REJECTED, check_observations, diagnostic_contract, pair


def load(path):
    return json.loads(path.read_text())


def exact(actual, expected, label):
    # JSON equality alone equates false with 0 and true with 1.
    if digest(actual) != digest(expected):
        raise ValueError(f"Unexpected {label}")


def named_output(log, name):
    return samples(log.read_text(), SOURCES[-1].read_text(), name)


def control(folder, role, recorded, original):
    exact(load(folder / "receipt.json"), dict(
        compile=0, application=0, timeout=None, classes=recorded["artifact"],
        logs={name: file_hash(folder / name) for name in ("application.log", "compiler.log")},
    ), f"{role} status or log digest")
    exact(compiler_output(folder), compiler_output(original), f"{role} diagnostics")
    checked = read(folder, "oracle" if role == "oracle" else "control")
    exact(checked, recorded, f"{role} control compared with original classes, trace and values")
    exact(artifact(folder / "classes"), recorded["artifact"], f"{role} class files")
    isolated = folder / "isolated"
    if {p.name for p in isolated.iterdir()} != set(CASES.values()):
        raise ValueError(f"Unexpected {role} isolated cases")
    for name in set(CASES.values()):
        item = isolated / name
        log = item / "application.log"
        if {p.name for p in item.iterdir()} != {"application.log", "receipt.json"}:
            raise ValueError(f"Unexpected {role} outputs for {name}")
        exact(load(item / "receipt.json"), dict(scenario=name, application=0, sha256=file_hash(log)), role)
        exact(named_output(log, name), pair(name), f"{role} isolated {name}")


def compiler_output(folder, slot=None):
    lines = (folder / "compiler.log").read_text().splitlines()
    if lines and lines[0].startswith("Picked up JAVA_TOOL_OPTIONS:"):
        lines.pop(0)
    markers = [int(match[1]) for line in lines if (match := MARKER.fullmatch(line))]
    if markers != ([] if slot is None else [slot]):
        raise ValueError(f"Unexpected instrumentation in {folder}")
    return [s for s in lines if not MARKER.fullmatch(s)]


def trial(folder, key, slot=None):
    name = CASES[key]
    rejected = DIAGNOSTICS.get(key) in REJECTED
    receipt = load(folder / "receipt.json")
    logs = {"compiler.log"}
    expected = dict(compile=int(rejected), application=None if rejected else 0, timeout=None)
    values = isolated = None
    if not rejected:
        if not re.fullmatch(r"[a-f0-9]{64}", receipt.get("classes", "")):
            raise ValueError(f"Missing application class hash in {folder}")
        expected["classes"] = receipt["classes"]
        logs.add("application.log")
        values = samples((folder / "application.log").read_text(), SOURCES[-1].read_text())
        if slot is None:
            expected.update(scenario=name, control=0, mutated=0)
            logs.update(("control.log", "mutated.log"))
            isolated = {role: named_output(folder / (role + ".log"), name) for role in ("control", "mutated")}
    if {p.name for p in folder.iterdir()} != logs | {"receipt.json"}:
        raise ValueError(f"Unexpected log set in {folder}")
    expected["logs"] = {file: file_hash(folder / file) for file in logs}
    exact(receipt, expected, f"process status or log digest in {folder}")
    return dict(compiler=compiler_output(folder, slot), values=values, classes=expected.get("classes")), isolated


def confirm(key, slot, saved, local, clean):
    before = compiler_output(saved / "control")
    original, _ = trial(saved / key / "marked", key, slot)
    kind = DIAGNOSTICS.get(key)
    if kind:
        diagnostic_contract(kind, before, original["compiler"])
    name = CASES[key]
    for tag in ("first", "second"):
        attempt, isolated = trial(local / key / tag, key)
        exact(attempt, original, f"{tag} compilation, application or diagnostic change for {key}")
        if kind not in REJECTED:
            check_observations(key, clean, attempt["values"], isolated)
    if name == "portable.create":
        return "excluded_linkage"
    return kind or "application_pair"


def regenerated(plan, jar, classpaths):
    cp, compiler = inputs(classpaths)
    with TemporaryDirectory(prefix="replica-check-") as tmp:
        work = Path(tmp)
        local = build_plan(jar, cp, compiler, work, "full", plan["execution"]["timeout"])
        check_replica(plan, local)
        request = work / "selection.tsv"
        slots = {key: plan["selected"].index(key) for key in CASES}
        write_selection(plan, request, set(slots.values()))
        java_tools(jar, compiler, work, request)
        return {key: {v: file_hash(work / "plain" / v / f"{slot}.class") for v in VERSIONS}
                for key, slot in slots.items()}


def verify(source, plan, rows, shards, root, jar, classpaths):
    local = load(root / "local-plan.json")
    check_replica(plan, local)
    host = local["execution"]
    exact(local, dict(plan, execution=host), "replica inventory or source digests")
    if (set(host) != {"java", "timeout"} or type(host["timeout"]) is not int
            or host["java"].keys() != plan["execution"]["java"].keys()
            or any(not isinstance(value, str) or not value.strip() for value in host["java"].values())):
        raise ValueError("Missing or unexpected replication host metadata")
    exact(load(root / "replica.json"), dict(
        schema=1, original=digest(plan), replica=digest(local), cases=CASES,
        launcher=file_hash(Path(__file__).with_name("compiler_replica.py")),
        classes=regenerated(plan, jar, classpaths),
    ), "replication plan, launcher or mutated class hashes")
    outcomes = {}
    for version in VERSIONS:
        raw = part_folder(source, 0, shards) / version
        target = root / version
        if {p.name for p in target.iterdir()} != {"oracle", "before", "after", *CASES}:
            raise ValueError(f"Extra or missing trial in {target}")
        original = read(raw / "oracle", "oracle")
        baseline = read(raw / "control", "control")
        for role in ("oracle", "before", "after"):
            tag = "oracle" if role == "oracle" else "control"
            control(target / role, role, original if tag == "oracle" else baseline, raw / tag)
        for key, name in CASES.items():
            slot = plan["selected"].index(key)
            source_trial = part_folder(source, slot % shards, shards) / version
            if {p.name for p in (target / key).iterdir()} != {"first", "second"}:
                raise ValueError(f"Unexpected repeats for {key}")
            kind = confirm(key, slot, source_trial, target, original["samples"])
            result = dict(name=name, original=rows[slot]["status"], observation=kind)
            if outcomes.setdefault(key, result) != result:
                raise ValueError(f"Compiler versions disagree at {key}")
    return dict(purpose="independent-no-credit", execution=local["execution"], evidence=digest(local), cases=outcomes)
