"""Exact observation comparison, including the few versioned reference-engine defects."""
from collections import Counter
from dataclasses import dataclass
from itertools import zip_longest
import json
from pathlib import Path
import re

from replay import digest
from .build import LITE
from .programs import FIXED, HERE

CAUSE = "java.lang.IllegalStateException>java.lang.IllegalArgumentException"
THROWS = {
    "throws.denied": "java.lang.IllegalAccessException",
    "throws.lookup": "java.util.NoSuchElementException",
    "throws.ambiguous": "java.lang.IllegalArgumentException",
    "throws.before": "java.lang.reflect.InvocationTargetException>" + CAUSE,
    "throws.after": CAUSE,
    "throws.argument": CAUSE,
}


@dataclass(frozen=True)
class Difference:
    key: str
    operation: str
    expected: str
    actual: str


def operations(source: Path):
    return re.findall(r'observe\("(\w+)", "([\w.-]+)"\)', source.read_text())


def event_counts(events):
    return ",".join(f"{name}={value}" for name, value in Counter(events).items())


def expected(fixture: Path, version: str, surface: str, reference: str, *, throws=THROWS) -> list[str]:
    """Check the full transcript. Only fixed reference fixtures consult the discrepancy ledger."""
    sources = sorted(fixture.glob(surface.title() + "[0-9]*.kt"), key=lambda f: int(f.stem[4:]))
    keys = [key for path in sources for key in operations(path)]
    rows = reference.splitlines()
    for (key, operation), line in zip(keys, rows):
        fields = line.split("\t")
        if (len(fields) != 7 or fields[:3] != ["observe", key, operation] or not fields[3]
                or fields[4] != throws.get(operation, "") or (fields[3] == "-") != bool(fields[4])):
            raise ValueError(f"Unexpected observation for {key}.{operation}: {line!r}")
        if fields[5] != event_counts(fields[6].split(",") if fields[6] else []):
            raise ValueError(f"Invalid event counts for {key}.{operation}")
    # Reference discrepancies must match the complete, reviewed input and *both*
    # outputs. An upstream fix requires review even when the new answers now agree.
    for key, (api, file) in FIXED.items():
        path = fixture / file
        mirror = surface == "full" and api == "lite"
        if not path.exists() or (api != surface and not mirror):
            continue
        entry = json.loads((HERE / "reference.json").read_text())[key]
        if (version not in entry["kotlin"] or entry["sha256"] != digest(path)
                or (api == "lite" and entry["lite"] != LITE)):
            raise ValueError(f"Unreviewed version or source for {key} on {version}")
        fixed = operations(path)
        start, stop = len(keys), len(keys) + len(fixed)
        if [tuple(row.split("\t")[1:3]) for row in entry["reference"]] != fixed or (
                [tuple(row.split("\t")[1:3]) for row in entry["transformed"]] != fixed):
            raise ValueError(f"Incomplete reference contract for {key}")
        if rows[start:stop] != entry["transformed" if mirror else "reference"]:
            raise ValueError(f"Reference behavior changed for {key} on {version}: {rows[start:stop]!r}")
        rows[start:stop] = entry["transformed"]
        keys.extend(fixed)
    if not keys or len(keys) != len(set(keys)) or len(rows) != len(keys):
        raise ValueError(f"Missing, duplicate or extra {surface} observations: {len(rows)} for {len(keys)}")
    return rows


def compare(wanted: list[str], output: str) -> list[Difference]:
    mismatches = []
    for left, right in zip_longest(wanted, output.splitlines(), fillvalue=""):
        if left != right:
            fields = (left or right).split("\t")
            if len(fields) < 3 or fields[0] != "observe":
                raise ValueError(f"Malformed observation: {fields!r}")
            mismatches.append(Difference(fields[1], fields[2], left, right))
    return mismatches
