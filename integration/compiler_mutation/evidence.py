"""Classify complete observations. Process failures, changed bytecode and trace routes alone earn no credit."""
from collections import Counter
import json
import shutil
import subprocess

from .plan import VERSIONS, file_hash
from .runner import MARKER, SOURCES, SampleError, artifact, compile_program, report, run_program, samples

OUTCOMES = ("killed", "verified_exception", "survived", "uncovered", "compiler_error", "application_error", "report_error",
            "timed_out", "harness_error", "unstable", "version_disagreement")
JAVA = [[name, "unsupported operation requires JVM reflection"] for name in ("getDeclaredMethod", "getName")]


def save(path, data):
    path.write_text(json.dumps(data, sort_keys=True, indent=2) + "\n")


def execute(inputs, folder, plugin, timeout, *, keep=False, scenario=None, reference=None, split_stderr=False):
    folder.mkdir(parents=True)
    receipt = {"compile": None, "application": None, "timeout": None}
    try:
        receipt["compile"] = compile_program(inputs, folder, plugin, timeout)
        if receipt["compile"] == 0:
            receipt["application"] = run_program(inputs, folder, plugin, min(timeout, 30), split_stderr=split_stderr)
            receipt["classes"] = artifact(folder / "classes")
            if scenario and receipt["application"] == 0:
                receipt["scenario"] = scenario
                for role, src in (("control", reference), ("mutated", folder)):
                    receipt[role] = run_program(inputs, src, plugin, min(30, timeout),
                                                scenario=scenario, logfile=folder / f"{role}.log",
                                                split_stderr=split_stderr)
    except subprocess.TimeoutExpired:
        receipt["timeout"] = "compile" if receipt["compile"] is None else "application"
    finally:
        if not keep and (folder / "classes").exists():
            shutil.rmtree(folder / "classes")
    receipt["logs"] = {p.name: file_hash(p) for p in folder.glob("*.log")}
    save(folder / "receipt.json", receipt)


def read(folder, mode, slot=None):
    receipt = json.loads((folder / "receipt.json").read_text())
    logs = {p.name: file_hash(p) for p in folder.glob("*.log")}
    if receipt["logs"] != logs or "compiler.log" not in logs:
        raise ValueError(f"Stale or incomplete execution logs in {folder}")
    log = (folder / "compiler.log").read_text()
    hits = sorted(map(int, MARKER.findall(log)))
    if receipt["timeout"]:
        return dict(status="timed_out", phase=receipt["timeout"])
    if mode != "coverage" and hits != ([slot] if mode == "marked" else []):
        return dict(status="harness_error", reason="Unexpected instrumentation markers", hits=hits)
    if type(receipt["compile"]) is not int or receipt["compile"] != 0:
        errors = [line for line in log.splitlines() if "error:" in line or "exception:" in line or "Caused by:" in line]
        return dict(status="compiler_error", reason=(errors or log.splitlines() or ["no compiler output"])[-1][:300])
    if type(receipt["application"]) is not int or receipt["application"] != 0:
        return dict(status="application_error", reason=f"JVM exit {receipt['application']}")
    runtime = (folder / "application.log").read_text()
    program = SOURCES[-1].read_text()
    try:
        values = samples(runtime, program)
        if mode in ("control", "oracle", "coverage") and exceptions(values):
            return dict(status="application_error", exceptions=exceptions(values))
        data = dict(status="ok", samples=values, artifact=receipt["classes"], hits=hits)
        if "scenario" in receipt:
            isolated = dict(name=receipt["scenario"])
            for role in ("control", "mutated"):
                if receipt[role] != 0:
                    return dict(status="application_error", reason=f"Isolated {role} JVM exit {receipt[role]}")
                isolated[role] = samples((folder / f"{role}.log").read_text(), program, receipt["scenario"])
            data["isolated"] = isolated
    except SampleError as failure:
        return dict(status="harness_error", reason=str(failure)[:300])
    if mode != "oracle":
        try:
            trace = report(log, capture_coverage=True)
        except ValueError as failure:
            return dict(status="report_error", reason=str(failure)[:300])
        data.update(coverage=trace["coverage"], java=trace["diagnostics"], trace=trace["trace"])
    return data


def controls(root, count):
    original, default, instrumented = [read(root / name, name) for name in ("oracle", "control", "coverage")]
    if any(r["status"] != "ok" for r in (original, default, instrumented)):
        raise ValueError(f"Control failure in {root}")
    if original["samples"] != default["samples"] or default["java"] != JAVA or default["coverage"] != "consistent":
        raise ValueError(f"Full and Reflekt controls or REPORT contract disagree in {root}")
    hits = instrumented.pop("hits")
    if not hits or len(hits) != len(set(hits)) or not set(hits) <= set(range(count)):
        raise ValueError(f"Missing, duplicate or unplanned coverage marker in {root}")
    if default != {**instrumented, "hits": []}:
        raise ValueError(f"Instrumentation changed compiler behavior in {root}")
    return default, hits


def observations(result):
    return {**result["samples"], "REPORT.java": result["java"], "REPORT.supportedCoverage": result["coverage"]}


# Only an exact, single observed exception can qualify. Class loading, verification, VM errors
# and arbitrary exceptions from the fixture stay outside the verified exception count.
NAMED_EXCEPTIONS = {
    "ERROR [java.lang.IllegalArgumentException]",
    "ERROR [java.lang.UnsupportedOperationException]",
    "ERROR [java.util.NoSuchElementException]",
    "ERROR [kotlin.jvm.KotlinReflectionNotSupportedError]",
}


def changed_cause(key, before, after):
    # Program.kt catches InvocationTargetException and prints its cause as an ordinary string.
    # A missing throw or a changed receiver counter is observable independently of that string.
    if key != "method.targetFailure/false":
        return False
    result = after.split("|", 2)[2]
    return result != "no failure" and result != before.split("|", 2)[2]


def exceptions(values, expected=None):
    return {k: v for k, v in values.items() if v.split("|", 2)[2].startswith("ERROR ")
            or (expected is not None and changed_cause(k, expected[k], v))}


def candidates(control, trial):
    """Keep the original and changed observation for the cross-version comparison."""
    if trial["status"] != "ok":
        return {}
    before, after = observations(control), observations(trial)
    if before.keys() != after.keys():
        raise ValueError("Mismatched observation sets")
    errors = exceptions(trial["samples"], control["samples"])
    values = sorted(k for k in trial["samples"] if k not in errors and before[k] != after[k])
    reports = sorted(k for k in after if k.startswith("REPORT.") and before[k] != after[k] and not errors)
    failures = sorted(k for k, v in errors.items() if k.endswith("/false") and
                      v.split("|", 2)[2] in NAMED_EXCEPTIONS and v.split("|", 2)[:2] == before[k].split("|", 2)[:2])
    return {k: ("killed", [before[k], after[k]]) for k in values + reports} | {
        k: ("verified_exception", [before[k], after[k]]) for k in failures
    }


def shared_witness(first, *rest):
    """Preserve selection order and compare structured REPORT responses by value."""
    return next((name for name, response in first.items()
                 if all(name in other and other[name] == response for other in rest)), None)


def classify(control, trial, repeat=None, *, witness=None):
    if trial["status"] != "ok":
        return trial
    available = candidates(control, trial)
    errors = exceptions(trial["samples"], control["samples"])
    if not available:
        return dict(status="application_error", exceptions=errors) if errors else dict(status="survived")
    key = witness or next(iter(available))
    status, change = available[key]
    scenario = None if key.startswith("REPORT.") else key.split("/")[0]
    if repeat is None:
        return dict(status="repeat", scenario=scenario)
    if repeat["status"] == "harness_error":
        return repeat
    before, after = observations(control), observations(trial)
    isolated = repeat.get("isolated")
    if {k:v for k, v in repeat.items() if k != "isolated"} != {**trial, "hits": []}:
        return dict(status="unstable", repeat=repeat["status"])
    if scenario:
        def pair(result):
            return {k:result[k] for k in (scenario + "/false", scenario + "/true")}
        if isolated != dict(name=scenario, control=pair(before), mutated=pair(after)):
            return dict(status="unstable", reason="Independent observation did not reproduce")
    result = dict(status=status, witnesses={key: change})
    if errors:
        result["exceptions"] = errors
    return result


def decide(folder, baseline, slot, key, *, repeat=None):
    """Choose one shared observation before scheduling fresh JVMs, also during raw replay."""
    marked, choices = {}, []
    for version in VERSIONS:
        control, reached = baseline[version]
        target = folder / version / key
        if slot in reached:
            trial = read(target / "marked", "marked", slot)
        elif target.exists():
            raise ValueError(f"Uncovered site has unexpected trial outputs in {target}")
        else:
            trial = dict(status="uncovered")
        marked[version] = trial
        choices.append(candidates(control, trial))
    witness = shared_witness(*choices)

    results = {}
    for version, trial in marked.items():
        control = baseline[version][0]
        plain = folder / version / key / "plain"
        decision = classify(control, trial, witness=witness)
        if decision["status"] == "repeat":
            if repeat is not None:
                repeat(version, plain, decision["scenario"])
            decision = classify(control, trial, read(plain, "plain"), witness=witness)
        elif plain.exists():
            raise ValueError(f"Unexpected repeated trial in {plain}")
        results[version] = decision
    return results


def combine(details):
    if set(details) != set(VERSIONS):
        raise ValueError("Each site requires evidence for both compiler versions")
    statuses = {result["status"] for result in details.values()}
    if not statuses <= set(OUTCOMES):
        raise ValueError(f"Unclassified observations: {statuses}")
    if "harness_error" in statuses or "unstable" in statuses:
        return "harness_error" if "harness_error" in statuses else "unstable"
    if statuses in ({"killed"}, {"verified_exception"}):
        common = shared_witness(*(r["witnesses"] for r in details.values()))
        return next(iter(statuses)) if common is not None else "version_disagreement"
    return next(iter(statuses)) if len(statuses) == 1 else "version_disagreement"


MINIMUM_PERCENT = 40
TARGET_PERCENT = 85
GATE_HELP = (f"Require a complete verified campaign with at least {MINIMUM_PERCENT}%% killed. "
             f"The {TARGET_PERCENT}%% engineering target is reported separately.")


def _required(count, percent):
    if type(count) is not int or count < 0:
        raise ValueError("Expected a nonnegative site count")
    return (percent * count + 99) // 100


def minimum_kills(count):
    return _required(count, MINIMUM_PERCENT)


def target_kills(count):
    return _required(count, TARGET_PERCENT)


def requirements(count):
    return dict(minimum_percent=MINIMUM_PERCENT, target_percent=TARGET_PERCENT,
                minimum=minimum_kills(count), target=target_kills(count))


def assessment(count, killed, *, eligible, blocked):
    """Only complete, unblocked campaigns can satisfy either threshold."""
    limits = requirements(count)
    if not count or type(killed) is not int or not 0 <= killed <= count:
        raise ValueError("Expected verified kills within a nonempty population")
    verified = eligible and not blocked
    return dict(**limits, denominator=count, killed=killed, eligible=eligible,
                more_needed=max(0, limits["minimum"] - killed),
                more_to_target=max(0, limits["target"] - killed),
                passed=verified and killed >= limits["minimum"],
                target_met=verified and killed >= limits["target"])


def score(rows, count):
    totals = Counter(row["status"] for row in rows)
    if sum(totals.values()) != count or not count or set(totals) - set(OUTCOMES):
        raise ValueError("Incomplete or unclassified mutation population")
    return dict(denominator=count, **{name: totals[name] for name in OUTCOMES})
