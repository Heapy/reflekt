"""Audit an existing compiler census. Never replace statuses or award gate points."""
from argparse import ArgumentParser
from collections import Counter, defaultdict
import json
from pathlib import Path
import re

from compiler_campaign import aggregate, part_folder, replay
from compiler_mutation.evidence import NAMED_EXCEPTIONS, exceptions, save, score
from compiler_mutation.plan import ROOT, VERSIONS, digest, file_hash
from compiler_mutation.runner import SOURCES, normalize, samples
from mode_diagnostics import diagnostics
from compiler_replica import source_plan
from compiler_replica_cases import EXPECTED, pair


def load(path):
    return json.loads(path.read_text())


def campaign(root, expected):
    plan = source_plan(root, expected)
    for name, fingerprint in plan["inputs"].items():
        path = (ROOT / name).resolve()
        if not path.is_relative_to(ROOT) or file_hash(path) != fingerprint:
            raise ValueError(f"Source differs from recorded plan: {name}")
    manifest = load(root / "manifest.json")
    shards = manifest["shards"]
    if (manifest["plan"] != expected or type(shards) is not int or not 1 <= shards <= len(plan["selected"])
            or set(root.glob("part-*")) != {part_folder(root, i, shards) for i in range(shards)}):
        raise ValueError("Unexpected or missing shards")
    parts = []
    for i in range(shards):
        raw = replay(plan, root, i, shards)
        if digest(raw) != digest(load(part_folder(root, i, shards) / "part.json")):
            raise ValueError(f"Raw replay differs from saved part {i}")
        parts.append(raw)
    rows = aggregate(plan, parts)
    summary = load(root / "summary.json")
    strict = score(rows, len(plan["selected"]))
    if (digest(rows) != digest(load(root / "results.json")) or digest(strict) != digest(summary["result"])
            or summary["plan"] != expected or summary["controls"] != parts[0]["controls"]
            or summary["compiler"] != plan["compiler"] or summary["execution"] != plan["execution"]):
        raise ValueError("Inconsistent original census")
    return plan, rows, shards


def application(path, name="application", scenario=None):
    return samples((path / (name + ".log")).read_text(), SOURCES[-1].read_text(), scenario)


def original_exception(details, folder, key):
    # The campaign has already checked log hashes, Full, control and marker-free repeats.
    # Separately require the fixture's known value, epoch, one read and exact rejected pair.
    observed = []
    collateral = False
    for v in VERSIONS:
        (name, witness), = details[v]["witnesses"].items()
        scenario = name.removesuffix("/false")
        error = witness[1].split("|", 2)[-1]
        if scenario not in EXPECTED or not name.endswith("/false") or error not in NAMED_EXCEPTIONS:
            raise ValueError(f"Unspecified exception witness at {key}")
        plain = folder / v / key / "plain"
        before, after = pair(scenario), pair(scenario, error)
        if (witness != [before[name], after[name]] or application(plain, "control", scenario) != before
                or application(plain, "mutated", scenario) != after):
            raise ValueError(f"Unexplained isolated behavior at {key}/{v}")
        original = application(folder / v / "oracle")
        if not before.items() <= original.items():
            raise ValueError(f"Unexpected Full result at {key}/{v}")
        collateral |= application(plain) != {**original, **after}
        observed.append((scenario, error))
    if len(set(observed)) != 1:
        raise ValueError(f"Different isolated witnesses at {key}")
    scenario, error = observed[0]
    return dict(scenario=scenario, error=error, other_changes=collateral)


def compiler_failure(log):
    if re.search(r"^(?:Caused by:|exception:|Exception in thread|\s+at \S+\()", log, re.M):
        return "compiler_crash"
    errors = [s for s in log.splitlines() if "error: " in s]
    if errors and all(re.fullmatch(r".+\.kt:\d+:\d+: error: reflekt .+", s) for s in errors):
        return "source_diagnostic"
    if errors and all(s.startswith("error: reflekt ") for s in errors):
        return "plugin_diagnostic"
    if any("generated invalid IR" in s for s in errors):
        return "invalid_ir"
    return "unclassified"


def application_candidates(original, trial):
    result = set()
    for name, value in exceptions(trial).items():
        rejection = name.removesuffix("/false") + "/true"
        epoch = original[name].split("|", 1)[0]
        if (name.endswith("/false") and trial[rejection] == original[rejection] == f"{epoch}|1|RECEIVER"
                and value.startswith(f"{epoch}|1|") and original[name].startswith(f"{epoch}|1|")):
            result.add((name, value))
    return result


def candidate_group(controls, cases):
    paired = [application_candidates(a, b) for a, b in zip(controls, cases, strict=True)]
    names = {name for name, _ in paired[0]}
    if not names or any(samples != paired[0] for samples in paired):
        return "no_shared_pair"
    if any({k for k, v in b.items() if a.get(k) != v} != names for a, b in zip(controls, cases, strict=True)):
        return "other_changes"
    chains = {response.split("|", 2)[-1] for _, response in paired[0]}
    if chains & {"ERROR [java.lang.NoSuchFieldError]",
                 "ERROR [java.lang.NoClassDefFoundError, java.lang.ClassNotFoundException]"}:
        return "linkage_or_vm"
    # This labels observed shapes for investigation. It grants no credit.
    if not all(re.fullmatch(
            r"ERROR \[(?:java\.lang\.reflect\.InvocationTargetException, )?java\.lang\."
            r"(?:ClassCast|IllegalState|IllegalAccess|IndexOutOfBounds|IllegalArgument|ArrayIndexOutOfBounds|"
            r"NullPointer|ArrayStore)Exception\]", c) for c in chains):
        return "unexplained_exception"
    return "single_pair_candidate" if len(names) == 1 else "multiple_pairs"


def error_group(row, folder):
    status, key = row["status"], row["id"]
    trials = [folder / v / key / "marked" for v in VERSIONS]
    if status == "compiler_error":
        kinds = {compiler_failure((t / "compiler.log").read_text()) for t in trials}
        return next(iter(kinds)) if len(kinds) == 1 else "target_disagreement"
    if status == "application_error" and any("reason" in d for d in row["versions"].values()):
        return "process_failure"
    controls = [application(folder / v / "oracle") for v in VERSIONS]
    cases = [application(t) for t in trials]
    if status == "report_error":
        return "unchanged_application" if controls == cases else "application_also_changed"
    return candidate_group(controls, cases)


def messages_delta(before, after):
    left = Counter(diagnostics(before, "REPORT"))
    right = Counter(diagnostics(after, "REPORT"))
    return dict(added=sorted((right - left).elements()), missing=sorted((left - right).elements()))


def compiler_signal(folder):
    trace = normalize((folder / "compiler.log").read_text())
    return load(folder / "receipt.json")["classes"], trace


def survivor_signal(clean, folder, key):
    # The full replay already checked both controls, marker slots and log hashes.
    # A new warning at another coordinate can replace one with an identical name.
    versions = {}
    for version in VERSIONS:
        classes, trace = compiler_signal(folder / version / key / "marked")
        artifact, baseline = clean[version]
        delta = messages_delta(baseline, trace) if trace != baseline else {}
        versions[version] = dict(classes_changed=classes != artifact, trace_changed=trace != baseline,
                                 messages={k: v for k, v in delta.items() if v})
    first, second = versions.values()
    return first if first == second else dict(disagreement=versions)


def inspect(root, plan, rows, shards):
    recorded, groups, investigations = {}, defaultdict(Counter), {}
    methods, signals = defaultdict(list), {}
    control = {v: compiler_signal(part_folder(root, 0, shards) / v / "control") for v in VERSIONS}
    sites = {s["id"]: s for s in plan["sites"]}
    for index, row in enumerate(rows):
        key, status = row["id"], row["status"]
        folder = part_folder(root, index % shards, shards)
        if status == "verified_exception":
            recorded[key] = original_exception(row["versions"], folder, key)
        elif status in {"compiler_error", "application_error", "report_error"}:
            kind = error_group(row, folder)
            groups[status][kind] += 1
            investigations[key] = dict(status=status, kind=kind)
        elif status == "survived":
            signals[key] = survivor_signal(control, folder, key)
        if status in {"uncovered", "survived"}:
            site = sites[key]
            signature = (status, site["owner"], site["method"], site["descriptor"])
            methods[signature].append(key)
    targets = [
        dict(status=sign[0], owner=sign[1], method=sign[2], descriptor=sign[3], count=len(keys), ids=keys)
        for sign, keys in sorted(methods.items(), key=lambda item: (-len(item[1]), item[0]))
    ]
    return dict(purpose="diagnostic-only", plan=digest(plan), original=score(rows, len(plan["selected"])),
                results=file_hash(root / "results.json"), failure_groups=groups, recorded=recorded,
                isolated_only=sum(v["other_changes"] for v in recorded.values()),
                investigations=investigations, targets=targets, survivors=signals,
                changed_diagnostics=sum(bool(signal.get("messages")) for signal in signals.values()))


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--plan-id", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--replica", type=Path)
    parser.add_argument("--jar", type=Path)
    parser.add_argument("--inputs", type=Path)
    args = parser.parse_args()
    optional = [args.replica, args.jar, args.inputs]
    if any(optional) and not all(optional):
        parser.error("--replica, --jar and --inputs must be supplied together")
    if args.out.exists() or any(args.out.resolve().is_relative_to(p.resolve()) for p in (args.source, args.replica) if p):
        parser.error("Use a new report file outside the evidence folders")
    plan, rows, shards = campaign(args.source, args.plan_id)
    result = inspect(args.source, plan, rows, shards)
    if args.replica:
        from compiler_replica_check import verify
        result["replication"] = verify(args.source, plan, rows, shards, args.replica, args.jar, args.inputs)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    save(args.out, result)
    print(json.dumps({k: v for k, v in result.items() if k not in {"targets", "recorded", "investigations", "survivors"}}, indent=2))


if __name__ == "__main__":
    main()
