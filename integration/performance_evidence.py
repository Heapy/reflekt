"""Audit one Reflekt revision from archived measurements. This never runs archived applications."""
import argparse
from collections import Counter
import json
from pathlib import Path
from tempfile import TemporaryDirectory

import benchmark_pair
import benchmark_runtime_pair
import benchmark_scale
import compare_budgets
import comparison_evidence
import dex_pair
import jit_pair
import matrix_evidence
import memory_evidence
import metadata_profile
import performance_runs as runs
from benchmark_inputs import ORIGINAL, check_input, raw_json, same


def checks(measurements):
    result = {}
    for row in measurements:
        if row["budget"] == "monitor":
            continue
        key = row["metric"], row["unit"], row.get("source"), row["budget"]
        if key in result or row["verdict"] not in ("met", "uncertain", "missed", "incomparable"):
            raise ValueError(f"Repeated or unverified budget {key}")
        result[key] = row
    if not result:
        raise ValueError("No candidate budgets")
    return result


def decisions(primary, repeat=None):
    """Match verdicts, never pool absolute readings from different machines."""
    first = checks(primary)
    second = checks(repeat) if repeat is not None else None
    if second is not None and second.keys() != first.keys():
        raise ValueError("The repetition used different workloads or budgets")
    results = []
    for key, row in first.items():
        observations = [row] if second is None else [row, second[key]]
        verdicts = {obs["verdict"] for obs in observations}
        state = row["verdict"] if len(verdicts) == 1 else "disagreement"
        if second is not None and state == "missed":
            state = "repeated miss"
        metric, unit, source, budget = key
        results.append(dict(metric=metric, unit=unit, source=source, budget=budget, state=state,
                            measurements=observations))
    return results


def verdict(results):
    states = {row["state"] for row in results}
    if states & {"missed", "repeated miss"}:
        return "missed"
    return "met" if states == {"met"} else "repeat"


def assess(suites, legacy, primary=None, repeat=None):
    missing = sorted(set(runs.SUITES) - set(suites))
    results = decisions(primary, repeat) if primary else []
    status = verdict(results) if results else "unmeasured"
    complete = not (missing or legacy) and bool(results)
    return dict(complete=complete, accepted=complete and status == "met", missing=missing,
                legacy=legacy, primary=status, counts=dict(Counter(row["state"] for row in results)),
                checks=results)


def primary_budgets(folder, after, passed):
    for side in ("before", "after"):
        for suite in ("api", "dispatch", "scale"):
            raw = raw_json(folder / side / suite / "measurements.json")
            check_input(raw, side, after)
            if suite == "scale":
                same(raw.get("buildProtocol"), benchmark_pair.BUILD_PROTOCOL, "paired build protocol")
            else:
                same(raw.get("startupProtocol"), benchmark_runtime_pair.STARTUP_PROTOCOL, "runtime protocol")
    with TemporaryDirectory() as work:
        target = Path(work)
        outcome = compare_budgets.compare(folder, ORIGINAL, after, "standard", output=target)
        for name in ("budgets.json", "budget-status.json", "summary.md"):
            if (target / name).read_bytes() != (folder / name).read_bytes():
                raise ValueError(f"{name} differs from the paired observations")
    same(passed, outcome["met"], "workflow gate")
    rows = raw_json(folder / "budgets.json")
    same(outcome["met"], all(r["verdict"] == "met" for r in checks(rows).values()), "primary eligibility")
    return rows


def comparison(root, after, legacy):
    reports = {suite: comparison_evidence.replay(root / f"jmh-{suite}-standard", after, suite, legacy=legacy)
               for suite in ("all", "dispatch")}
    reports["scale"] = benchmark_scale.replay(root / "scale-standard", after)
    for suite, item in reports.items():
        for key in ("published", "java", "platform"):
            same(item[key], reports["all"][key], f"comparison {suite} {key}")
    return dict(methods=sum(len(entries) for suite in ("all", "dispatch") for entries in reports[suite]["warm"].values()),
                coldJvms=sum(len(entries) for suite in ("all", "dispatch") for entries in reports[suite]["cold"].values()),
                classes=reports["scale"]["classes"])


def verify(suite, stamp, root, after, legacy):
    folders = [root / artifact["name"] for artifact in stamp["artifacts"]]
    if suite == "comparison":
        return comparison(root, after, legacy)
    if suite == "dex":
        return {k: dex_pair.replay(root / f"dex-pair-{k}", after, k)["comparison"] for k in runs.KOTLIN}
    folder, = folders
    if suite == "primary":
        rows = primary_budgets(folder, after, stamp["gatePassed"])
        size, = (r["after"] for r in rows if r["metric"] == "Minimal runtime" and r["unit"] == "KiB")
        return dict(measurements=rows, advisoryRuntimeKiB=size, excessKiB=size - 200)
    if suite in ("memory", "memory-daemon"):
        if {p.name for p in folder.iterdir() if p.is_dir()} != set(runs.KOTLIN):
            raise ValueError("Expected both compiler versions")
        return {k: dict(rounds=len(memory_evidence.replay(folder / k, after, k, "standard", suite == "memory-daemon")))
                for k in runs.KOTLIN}
    if suite == "jit":
        report = jit_pair.verify(folder, after)
        return dict(cases=len(report["rows"]), receivers=sorted({row["classes"] for row in report["rows"]}))
    if suite == "metadata":
        same(raw_json(folder / "measurements.json")["profile"], "standard", "metadata profile")
        return dict(jvms=metadata_profile.replay(folder, after=after))
    if suite == "matrix":
        report = matrix_evidence.replay(folder, after, legacy=legacy)
        return dict(rows=len(report["results"]), threads=sorted({row["threads"] for row in report["results"]}))
    if suite == "large":
        return dict(classes=benchmark_scale.replay(folder, after, large=True)["classes"])
    raise ValueError(f"Unrecognized suite {suite}")


def summaries(suite, stamp, root):
    for item in stamp["artifacts"]:
        folder = root / item["name"]
        for sub in runs.KOTLIN if suite in ("memory", "memory-daemon") else ("",):
            path = folder / sub / "summary.md"
            yield item["name"] + (f"-{sub}" if sub else ""), path.read_text()


def markdown(data):
    lines = ["# Reflekt performance evidence", "",
             f"Baseline `{data['before']}` · Candidate `{data['after']}`.",
             f"Paired budgets **{data['primary']}** · Evidence **{'complete' if data['complete'] else 'incomplete'}**.",
             "Independent runs retain separate measurements and intervals. No timings are pooled across hosts.", ""]
    if data["legacy"]:
        lines += ["Historical JMH archives lack commands, matrix binaries and cold JVM logs. They cannot pass acceptance.", ""]
    if data["missing"]:
        lines += ["Missing suites — " + ", ".join(data["missing"]), ""]
    if data["checks"]:
        lines += [" · ".join(f"{n} {state}" for state, n in sorted(data["counts"].items())), ""]
        size = data["reports"]["primary"]["advisoryRuntimeKiB"]
        lines += [f"The minimal runtime measured {size:.3f} KiB against the advisory target of 200 KiB.", ""]
        if data["counts"].keys() & {"uncertain", "incomparable", "disagreement"}:
            lines += ["Repeat inconclusive measurements on the same revision. Opposing decisions remain unresolved.", ""]
        if any(row["state"] != "met" for row in data["checks"]):
            lines += ["| Check | Source | Budget | Decision |", "|---|---|---|---|"]
            for row in data["checks"]:
                if row["state"] != "met":
                    lines.append(f"| {row['metric']} | {row['source'] or '—'} | {row['budget']} {row['unit']} | {row['state']} |")
            lines.append("")
    lines += ["## Verified reports", "",
              "Each original-to-candidate pair shares one runner. The JVM matrix, large projects and comparison measure the "
              "candidate only. Heap, GC, inlining, RSS and DEX observations inform the review without adding timing limits.", ""]
    for suite, item in data["reports"].items():
        run = item["provenance"]["run"]
        links = " · ".join(f"[{name}]({name}.md)" for name in item["reports"])
        lines.append(f"- [{suite} run {run}](https://github.com/{runs.REPO}/actions/runs/{run}) · {links}")
    return "\n".join(lines) + "\n"


def replay(packet, output, after, selected, *, repeat=None, legacy=False, fetch=False):
    packet, output = packet.resolve(), output.resolve()
    batches = dict(selected)
    if repeat is not None:
        if repeat <= 0 or repeat in selected.values() or "primary" not in selected:
            raise ValueError("An independent repeat requires a distinct primary comparison")
        batches["repeat"] = repeat
    if output == packet or any((packet / name) in (output, *output.parents) for name in batches):
        raise ValueError("Write the assessment separately from the input archives")
    output.mkdir(parents=True, exist_ok=True)
    for name in ("assessment.json", "summary.md"):
        (output / name).unlink(missing_ok=True)
    reports, texts = {}, {}
    for key, run in batches.items():
        suite = "primary" if key == "repeat" else key
        print(f"Checking {key} at {run}", flush=True)
        if fetch:
            runs.acquire(packet / key, suite, run, after)
        with TemporaryDirectory() as work:
            folder = Path(work)
            stamp = runs.restore(packet / key, folder, suite, run, after)
            proof = verify(suite, stamp, folder, after, legacy)
            names = []
            for name, body in summaries(suite, stamp, folder):
                label = "repeat-" + name if key == "repeat" else name
                names.append(label)
                texts[label] = body
            reports[key] = dict(provenance=stamp, reports=names, **proof)
    rows = {key: item.pop("measurements") for key, item in reports.items() if "measurements" in item}
    status = assess(selected, legacy, rows.get("primary"), rows.get("repeat"))
    data = dict(before=ORIGINAL, after=after, reports=reports, **status)
    for name, body in texts.items():
        (output / f"{name}.md").write_text(body)
    (output / "summary.md").write_text(markdown(data))
    (output / "assessment.json").write_text(json.dumps(data, indent=2, allow_nan=False) + "\n")
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--after", required=True, help="Full 40-character candidate commit ID")
    parser.add_argument("--packet", type=Path, required=True, help="Directory holding the CI receipts and ZIPs")
    parser.add_argument("--output", type=Path, required=True, help="Separate directory for verified results")
    parser.add_argument("--fetch", action="store_true", help="Refresh CI receipts and fetch missing ZIPs with gh")
    parser.add_argument("--partial", action="store_true", help="Allow a subset for diagnostic replay")
    parser.add_argument("--legacy", action="store_true", help="Read historical matrix and comparison evidence")
    parser.add_argument("--repeat-primary", type=int, help="Another strict primary workflow from this candidate")
    parser.add_argument("--require-met", action="store_true", help="Require a complete current packet and all budgets met")
    parser.add_argument("runs", nargs="+", metavar="SUITE=RUN", help=", ".join(runs.SUITES))
    args = parser.parse_args()
    selected = runs.select(args.runs, partial=args.partial)
    result = replay(args.packet, args.output, args.after, selected,
                    legacy=args.legacy, repeat=args.repeat_primary, fetch=args.fetch)
    print(f"Budgets {result['primary']}. Verified reports in {args.output}.")
    if args.require_met and not result["accepted"]:
        raise SystemExit("Performance acceptance remains open")


if __name__ == "__main__":
    main()
