"""Read the opt-in Reflekt compiler trace for one Kotlin compilation."""
from collections import Counter
from dataclasses import dataclass
import re
import sys
from pathlib import Path


@dataclass(frozen=True)
class Decision:
    source: str
    line: int
    column: int
    operation: str
    route: str
    risk: bool

    @property
    def file(self):
        return re.split(r"[/\\]", self.source)[-1]


TRACE = re.compile(r"^i: (.+\.kts?):(\d+):(\d+)\s+Reflekt decision (\d+) (\S+) (\w+) risk=(true|false)$")
TOTAL = re.compile(r"Reflekt compilation report: calls=(\d+) constants=(\d+) direct=(\d+) "
                   r"standard=(\d+) indexed=(\d+) fallback=(\d+) unsupported=(\d+) supportedCoverage=(\S+)$")
ROUTES = ("Constant", "Direct", "Standard", "Indexed", "Fallback", "Unsupported")


def supported_coverage(routes):
    eligible = sum(routes.values()) - routes["Standard"]
    if eligible == 0:
        return "n/a"
    selected = routes["Constant"] + routes["Direct"] + routes["Indexed"]
    # The JVM formatter rounds positive half-tenths up, including 1/16 = 6.25%.
    tenths = (1000 * selected + eligible // 2) // eligible
    return f"{tenths // 10}.{tenths % 10}%"


def read_trace(log):
    """Refuse partial logs, merged invocations and disagreement with the aggregate report."""
    lines = log.splitlines()
    reports = [line for line in lines if "Reflekt compilation report:" in line]
    if len(reports) != 1:
        raise ValueError(f"Expected one compilation report, got {len(reports)}")
    summary = TOTAL.search(reports[0].rstrip())
    if not summary:
        raise ValueError(f"Invalid compilation report: {reports[0]}")
    rows = {}
    for line in lines:
        if "Reflekt decision " not in line:
            continue
        match = TRACE.search(line)
        if not match:
            raise ValueError(f"Invalid decision line: {line}")
        name, number, offset, ordinal, operation, route, risk = match.groups()
        if len(operation.split("|")) != 9 or route not in (*ROUTES, "Invalid"):
            raise ValueError(f"Unknown decision: {line}")
        index = int(ordinal)
        if index in rows:
            raise ValueError(f"Duplicate decision {index}")
        rows[index] = Decision(name, int(number), int(offset), operation, route, risk == "true")
    *fields, coverage = summary.groups()
    calls, *counts = map(int, fields)
    expected = Counter(dict(zip(ROUTES, counts)))
    if sorted(rows) != list(range(1, calls + 1)):
        raise ValueError(f"Incomplete decision sequence for {calls} calls")
    actual = Counter("Unsupported" if r.route == "Invalid" else r.route for r in rows.values())
    if any(actual[key] != expected[key] for key in ROUTES):
        raise ValueError(f"Trace contains {len(rows)}/{calls} decisions. Expected {expected}, got {actual}")
    computed = supported_coverage(actual)
    if coverage != computed:
        raise ValueError(f"Expected supportedCoverage={computed}, got {coverage}")
    return [rows[i] for i in range(1, calls + 1)]


if __name__ == "__main__":
    decisions = read_trace(Path(sys.argv[1]).read_text())
    controls = {(row.operation, row.route, row.risk) for row in decisions if row.file == "Unsupported.kt"}
    required = {
        ("KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|isFinal|0||kotlin.Boolean|false", "Constant", False),
        ("KOTLIN|kotlin.reflect.full|kotlin.reflect.KCallable|GET|contextParameters|0||kotlin.collections.List|false",
         "Indexed", True),
        ("KOTLIN|kotlin.reflect.jvm|kotlin.reflect.KFunction|GET|javaMethod|0||java.lang.reflect.Method|false",
         "Unsupported", True),
    }
    if required - controls:
        raise ValueError(f"Missing REPORT controls: {required - controls}")
    print(f"Verified {len(decisions)} individual compiler decisions")
