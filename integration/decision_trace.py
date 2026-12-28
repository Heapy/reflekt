"""Read the opt-in Reflekt compiler trace for one Kotlin compilation."""
from collections import Counter
from dataclasses import dataclass
import argparse
import re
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


class CoverageMismatch(ValueError):
    """The sole difference in a complete single-module trace is a well-formed percentage."""

    def __init__(self, rows, expected, actual):
        super().__init__(f"Expected supportedCoverage={expected}, observed {actual}")
        self.rows = rows
        self.expected = expected
        self.actual = actual


def supported_coverage(routes):
    eligible = sum(routes.values()) - routes["Standard"]
    if eligible == 0:
        return "n/a"
    selected = routes["Constant"] + routes["Direct"] + routes["Indexed"]
    # The JVM formatter rounds positive half-tenths up, including 1/16 = 6.25%.
    tenths = (1000 * selected + eligible // 2) // eligible
    return f"{tenths // 10}.{tenths % 10}%"


def read_trace(log, *, source_modules=None, empty_compilations=0):
    """Match complete traces to the multiset of summaries, independent of Gradle's output order.

    By default this expects a single compilation with any number of sources. The operation
    matrix has one distinct traced file per module, so its independent ordinals can interleave.
    """
    lines = log.splitlines()
    reports = Counter()
    groups = {None: {}} if source_modules is None else {name: {} for name in source_modules}
    origins = {}
    for line in lines:
        if "Reflekt compilation report:" in line:
            summary = TOTAL.search(line.rstrip())
            if not summary:
                raise ValueError(f"Invalid compilation report: {line}")
            reports[summary.groups()] += 1
        if "Reflekt decision " not in line:
            continue
        match = TRACE.search(line)
        if not match:
            raise ValueError(f"Invalid decision line: {line}")
        name, number, offset, ordinal, operation, route, risk = match.groups()
        if len(operation.split("|")) != 9 or route not in (*ROUTES, "Invalid"):
            raise ValueError(f"Unknown decision: {line}")
        decision = Decision(name, int(number), int(offset), operation, route, risk == "true")
        module = None
        if source_modules is not None:
            module = decision.file
            if module not in groups or origins.setdefault(module, name) != name:
                raise ValueError(f"Unexpected or ambiguous source for {module}: {name}")
        rows = groups[module]
        index = int(ordinal)
        if index in rows:
            raise ValueError(f"Duplicate decision {index} in {module}")
        rows[index] = decision

    actual, ordered = Counter(), []
    for module, rows in groups.items():
        if sorted(rows) != list(range(1, len(rows) + 1)):
            raise ValueError(f"Incomplete decision sequence for {module}")
        counts = Counter("Unsupported" if r.route == "Invalid" else r.route for r in rows.values())
        summary = (str(len(rows)), *(str(counts[key]) for key in ROUTES), supported_coverage(counts))
        actual[summary] += 1
        ordered.extend(rows[i] for i in sorted(rows))
    if empty_compilations:
        actual[("0", *("0" for _ in ROUTES), "n/a")] += empty_compilations
    if actual != reports:
        if source_modules is None and not empty_compilations and reports.total() == 1:
            expected, = actual
            observed, = reports
            if (expected[:-1] == observed[:-1] and
                    re.fullmatch(r"n/a|(?:100\.0|(?:0|[1-9][0-9]?)\.[0-9])%", observed[-1])):
                raise CoverageMismatch(ordered, expected[-1], observed[-1])
        raise ValueError(f"Trace summaries disagree. Missing {actual - reports}, extra {reports - actual}")
    return ordered


def same_sites(optimized, disabled):
    def sites(rows):
        return Counter((r.source, r.line, r.column, r.operation, r.risk) for r in rows)

    left, right = sites(optimized), sites(disabled)
    if not left or left != right:
        raise ValueError(f"Different source operations. Optimized only {left - right}, disabled only {right - left}")


def check_controls(decisions):
    controls = {(row.operation, row.route, row.risk) for row in decisions if row.file == "Unsupported.kt"}
    required = {
        ("KOTLIN|kotlin.reflect.full|kotlin.reflect.KClass|FUNCTION|cast|1|kotlin.Any|*|false", "Indexed", False),
        ("KOTLIN|kotlin.reflect.KClass|kotlin.reflect.KClass|GET|isFinal|0||kotlin.Boolean|false", "Constant", False),
        ("KOTLIN|kotlin.reflect.full|kotlin.reflect.KCallable|GET|contextParameters|0||kotlin.collections.List|false",
         "Indexed", True),
        ("KOTLIN|kotlin.reflect.jvm|kotlin.reflect.KFunction|GET|javaMethod|0||java.lang.reflect.Method|false",
         "Unsupported", True),
    }
    if required - controls:
        raise ValueError(f"Missing REPORT controls: {required - controls}")
    print(f"Verified {len(decisions)} individual compiler decisions")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("optimized", type=Path)
    parser.add_argument("--disabled", type=Path)
    parser.add_argument("--lite", action="store_true")
    args = parser.parse_args()
    decisions = read_trace(args.optimized.read_text())
    if args.disabled:
        same_sites(decisions, read_trace(args.disabled.read_text()))
    if not args.lite:
        check_controls(decisions)
