"""Compare all risky REPORT decisions with their source diagnostics in both modes."""
from collections import Counter
from pathlib import Path
import re
import sys
from urllib.parse import unquote

from decision_trace import read_trace


SOURCE = re.compile(r"([iew]): (.+\.kts?):(\d+):(\d+)\s+Reflekt (REPORT|STRICT): (.+) \((.+)\)")


def diagnostics(log, mode):
    severity = "e" if mode == "STRICT" else "i"
    rows = []
    for line in log.splitlines():
        # Gradle repeats the first error without its source position in the failure summary.
        if not line.startswith(("e: ", "i: ", "w: ")) or not re.search(r"Reflekt (REPORT|STRICT):", line):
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


def compare_modes(report, strict):
    risks = Counter((d.source, d.line, d.column, unquote(d.operation.split("|")[4])) for d in read_trace(report) if d.risk)
    rows = diagnostics(report, "REPORT")
    sites = Counter((path, line, column, op) for path, line, column, op, _ in rows)
    require_same("REPORT vs trace", risks, sites)
    require_same("STRICT vs REPORT", Counter(rows), Counter(diagnostics(strict, "STRICT")))
    return len(rows)


if __name__ == "__main__":
    folder = Path(sys.argv[1])
    total = compare_modes((folder / "REPORT.log").read_text(), (folder / "STRICT.log").read_text())
    print(f"Verified {total} source diagnostics across REPORT and STRICT")
