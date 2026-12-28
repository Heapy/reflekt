"""Replay paired component observations. No stage result changes an external score."""
from base64 import b64decode, b64encode

from compiler_mutation.runner import MARKER
from compiler_mutation.plan import VERSIONS, digest

MUTANTS = "marked", "plain", "repeat"
CONTROLS = "control", "coverage", "restored"


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def same(a, b, label):
    require(digest(a) == digest(b), f"{label} differ")


def decode(raw, kind):
    value = b64decode(raw, validate=True)
    require(b64encode(value).decode() == raw, "Noncanonical encoding")
    value = value.decode("utf-8")
    if kind is str:
        return value
    if kind is int:
        require(str(int(value)) == value and -(2**31) <= int(value) < 2**31, "Malformed Int")
        return int(value)
    require(kind is bool and value in ("true", "false"), "Malformed Boolean")
    return value == "true"


def validate(values, expected):
    require(values.keys() == expected.keys(), "Different observation keys")
    require(all(type(values[k]) is type(v) for k, v in expected.items()), "Different result types")


def read(stdout, stderr, status, expected, stamp, count):
    if status == "timeout":
        return {"status": "timeout"}
    require(type(status) is int, "Invalid process status")
    if status != 0:
        return {"status": "process_error", "exit": status}
    markers = set()
    for line in stderr.splitlines():
        match = MARKER.fullmatch(line)
        require(match, f"Unexpected stderr {line[:128]!r}")
        slot = int(match[1])
        require(0 <= slot < count and slot not in markers, f"Unexpected marker {slot}")
        markers.add(slot)
    values = {}
    shape = dict(expected, loaded=stamp)
    for line in stdout.splitlines():
        name, raw = line.split("\t")
        require(name not in values and name in shape, f"Wrong observation {name!r}")
        values[name] = decode(raw, type(shape[name]))
    validate(values, shape)
    require(values.pop("loaded") == stamp, "The process loaded the wrong class")
    return dict(status="ok", values=values, markers=sorted(markers))


def baseline(rows, expected):
    same(sorted(rows), sorted(CONTROLS), "Control labels")
    for label, obs in rows.items():
        require(obs["status"] == "ok", f"Failed control {label}: {obs['status']}")
        same(obs["values"], expected, f"Oracle and {label}")
        require(label == "coverage" or not obs["markers"], f"Unexpected markers at {label}")
    return set(rows["coverage"]["markers"])


def classify(rows, slot, expected, covered):
    same(sorted(rows), sorted(VERSIONS), "Target versions")
    for row in rows.values():
        same(sorted(row), sorted(MUTANTS), "Trial roles")
    if not covered:
        return {"status": "not_observed"}
    all_rows = [(label, obs) for row in rows.values() for label, obs in row.items()]
    if any(obs["status"] != "ok" for _, obs in all_rows):
        return {"status": "failed_trial"}
    for label, obs in all_rows:
        validate(obs["values"], expected)
        if obs["markers"] != ([slot] if label == "marked" else []):
            return {"status": "wrong_marker"}
    pair = []
    for version in VERSIONS:
        marked, plain, repeat = (rows[version][label]["values"] for label in MUTANTS)
        if plain != repeat:
            return {"status": "unstable"}
        if marked != plain:
            return {"status": "marker_sensitive"}
        pair.append(plain)
    if pair[0] != pair[1]:
        return {"status": "different_by_version"}
    values = pair[0]
    changes = {key: [v, values[key]] for key, v in expected.items() if v != values[key]}
    return dict(status="phase_difference", changes=changes) if changes else {"status": "unchanged"}
