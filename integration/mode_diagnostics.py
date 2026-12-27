"""Compare all risky REPORT decisions with their source diagnostics in both modes."""
import argparse
from collections import Counter
from pathlib import Path
import re
from urllib.parse import unquote

from decision_trace import read_trace


SOURCE = re.compile(r"([iew]): (.+\.kts?):(\d+):(\d+)\s+Reflekt (REPORT|STRICT): (.+) \((.+)\)")


def diagnostics(log, mode):
    severity = "e" if mode == "STRICT" else "i"
    rows = []
    for line in log.splitlines():
        # Gradle repeats the first error without its source position in the failure summary.
        if not line.startswith("e: ") and not re.match(r"[iw]: .*Reflekt (REPORT|STRICT):", line):
            continue
        match = SOURCE.fullmatch(line)
        if not match or match[1] != severity or match[5] != mode:
            raise ValueError(f"Unexpected {mode} diagnostic: {line}")
        rows.append((match[2], int(match[3]), int(match[4]), match[6], match[7]))
    if not rows:
        raise ValueError(f"No {mode} diagnostics")
    return rows


def require_same(label, expected, actual):
    missing, extra = expected - actual, actual - expected
    if missing or extra:
        raise ValueError(f"{label} mismatch. Missing {missing.most_common(5)}, extra {extra.most_common(5)}")


def verify_query(mode, log, requested):
    source = "history/src/main/kotlin/Query.kt"
    expected = Counter()
    for location in requested:
        op, line, column = location.rsplit(":", 2)
        expected[source, int(line), int(column), op, "indexed operation may require JVM fallback"] += 1
    actual = Counter(("/".join(path.split("/")[-5:]), line, column, op, reason)
                     for path, line, column, op, reason in diagnostics(log, mode))
    require_same(mode, expected, actual)


def compare_modes(report, strict):
    risks = Counter((d.source, d.line, d.column, unquote(d.operation.split("|")[4])) for d in read_trace(report) if d.risk)
    rows = diagnostics(report, "REPORT")
    sites = Counter((path, line, column, op) for path, line, column, op, _ in rows)
    require_same("REPORT vs trace", risks, sites)
    require_same("STRICT vs REPORT", Counter(rows), Counter(diagnostics(strict, "STRICT")))
    return len(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--query", choices=["STRICT", "REPORT"])
    mode.add_argument("--strict", type=Path, help="Compare the REPORT file at path with this STRICT log")
    parser.add_argument("--expect", nargs="+", metavar="OPERATION:LINE:COLUMN")
    args = parser.parse_args()
    if bool(args.query) != bool(args.expect):
        parser.error("--query and --expect must be used together")
    if args.query:
        verify_query(args.query, args.path.read_text(), args.expect)
    else:
        report = args.path if args.strict else args.path / "REPORT.log"
        strict = args.strict or args.path / "STRICT.log"
        total = compare_modes(report.read_text(), strict.read_text())
        print(f"Verified {total} source diagnostics across REPORT and STRICT")
