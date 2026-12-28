"""Delta-debug a typed recipe. Only a matching, executable witness accepts a reduction."""
from collections.abc import Callable
from dataclasses import dataclass, replace
import json
import re

from generate import Program
from .build import BuildError
from .observations import Difference, event_counts
from .programs import Fixture, RENDER


def nested_change(left, right):
    """Peel only equal wrappers emitted by types(). Preserve the return/parameter slot."""
    shapes = []
    for value in (left, right):
        match = re.fullmatch(r"\[s(\d+):(.+),s(\d+):(.+)]", value)
        if not match or any(int(match[i]) != len(match[i + 1]) for i in (1, 3)):
            return None
        shapes.append((match[2], match[4]))
    changes = []
    for slot, (a, b) in enumerate(zip(*shapes)):
        if a == b:
            continue
        while a.endswith(">") and b.endswith(">"):
            prefix = next((p for p in ("List<INVARIANT:", "List<OUT:", "Map<INVARIANT:String<>, INVARIANT:")
                           if a.startswith(p) and b.startswith(p)), None)
            if not prefix:
                break
            a, b = a[len(prefix):-1], b[len(prefix):-1]
        changes.append((slot, a, b))
    return tuple(changes)


@dataclass(frozen=True)
class Invocation:
    values: tuple[int | str, ...]
    count: int
    inner: bool | None
    explicit: tuple[str, ...]
    defaults: frozenset[str]


def bindings(program, operation, value, events):
    # Host.next returns salt + ++count. An extra default shifts later results, even if
    # their sources did not change. Recover the source of each value from its own trace.
    try:
        row = json.loads(value)
    except ValueError:
        return None
    inner = operation == "inner"
    if (not isinstance(row, list) or len(row) != 2 + inner or not isinstance(row[0], list)
            or len(row[0]) != len(program.arguments) or any(type(v) is not int for v in row[0])
            or type(row[1]) is not int or (inner and type(row[2]) is not bool)):
        return None
    explicit = [e for e in events if e.startswith("arg")]
    defaults = [f"default{i}" for i in program.arguments if f"default{i}" in events]
    # The receiver and explicit evaluations precede declaration-ordered defaults.
    # An out-of-order or repeated side effect needs its own exact transcript.
    if events != ["receiver", *explicit, *defaults, "body" if inner else "fold"]:
        return None
    values = {-i: f"arg{i}" for i in program.arguments if f"arg{i}" in explicit}
    values.update((program.salt + i, event) for i, event in enumerate(defaults, 1))
    return Invocation(tuple(values.get(v, v) for v in row[0]), row[1], row[2] if inner else None,
                      tuple(explicit), frozenset(defaults))


def witness(fixture: Fixture, difference: Difference):
    """Only normalize generated shapes we can decode. Everything else stays byte-exact."""
    key, op = difference.key, difference.operation
    program = next((p for p in fixture.programs if p.key == key), None)
    if not program or (program.family, op) not in (
            ("defaults", "mixed"), ("defaults", "omitted"), ("outer", "inner"), ("types", "nested")):
        return difference
    values, traces = [], []
    for line in (difference.expected, difference.actual):
        fields = line.split("\t")
        if len(fields) != 7 or fields[:3] != ["observe", key, op] or fields[4]:
            return difference
        events = fields[6].split(",") if fields[6] else []
        if fields[5] != event_counts(events):
            return difference
        values.append(fields[3])
        traces.append(events)
    if op == "nested":
        change = nested_change(*values)
        return (key, op, change) if change and not any(traces) else difference

    left, right = (bindings(program, op, value, events) for value, events in zip(values, traces))
    if not left or not right or left == right or left.explicit != right.explicit:
        return difference
    changes = tuple((index, a, b) for index, a, b in zip(program.arguments, left.values, right.values) if a != b)
    return (key, op, changes, right.count - left.count, left.inner, right.inner,
            left.defaults - right.defaults, right.defaults - left.defaults)


def subsets(items: tuple):
    """Try deleting everything, then halves, then progressively smaller adjacent chunks."""
    width = len(items)
    while width:
        for i in range(0, len(items), width):
            yield items[:i] + items[i + width:]
        width = (width + 1) // 2 if width > 1 else 0


def simplify(program: Program):
    for features in subsets(program.features):
        yield "features", replace(program, features=features)
    for supplied in subsets(program.supplied):
        yield "supplied", replace(program, supplied=supplied)
    for arguments in subsets(program.arguments):
        keep = tuple(i for i in program.supplied if i in arguments)
        yield "arguments", replace(program, arguments=arguments, supplied=keep)
    for key, start in (("depth", 1), ("nesting", 0)):
        for value in range(start, getattr(program, key)):
            yield key, replace(program, **{key: value})
    if program.nullable:
        yield "nullable", replace(program, nullable=False)


def proposals(fixture: Fixture, surface: str, target: Difference):
    others = tuple(p.key for p in fixture.programs if p.key != target.key)
    others += tuple(k for k in fixture.fixed if k != target.key)
    for remaining in subsets(others):
        keep = {target.key, *remaining}
        programs = tuple(p for p in fixture.programs if p.key in keep)
        fixed = tuple(k for k in fixture.fixed if k in keep)
        yield {"keep": sorted(keep)}, replace(fixture, programs=programs, fixed=fixed)

    for index, program in enumerate(fixture.programs):
        if program.key == target.key and not fixture.focus:
            focus = (surface, target.key, target.operation)
            yield {"focus": focus}, replace(fixture, focus=focus)
        for key, candidate in simplify(program):
            if program.key == target.key:
                checks = getattr(RENDER[candidate.family](candidate), surface)
                if target.operation not in checks:
                    continue
            programs = fixture.programs[:index] + (candidate,) + fixture.programs[index + 1:]
            yield {"program": program.key, key: getattr(candidate, key)}, replace(fixture, programs=programs)


def minimize(fixture: Fixture, surface: str, target: Difference,
             test: Callable[[Fixture], list[Difference]]) -> tuple[Fixture, list[dict], Difference]:
    signature = witness(fixture, target)
    seen = {fixture}
    edits = []
    while True:
        for edit, candidate in proposals(fixture, surface, target):
            if candidate in seen:
                continue
            seen.add(candidate)
            try:
                mismatches = test(candidate)
            except BuildError:
                continue
            matched = next((d for d in mismatches if witness(candidate, d) == signature), None)
            if matched is not None:
                target = matched
                fixture = candidate
                edits.append(edit)
                break
        else:
            return fixture, edits, target
