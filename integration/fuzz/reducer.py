"""Delta-debug a typed recipe. Only an exact, executable witness accepts a reduction."""
from collections.abc import Callable
from dataclasses import replace

from generate import Program
from .build import BuildError
from .observations import Difference
from .programs import Fixture, RENDER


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
             test: Callable[[Fixture], list[Difference]]) -> tuple[Fixture, list[dict]]:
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
            if target in mismatches:
                fixture = candidate
                edits.append(edit)
                break
        else:
            return fixture, edits
