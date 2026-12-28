"""Valid edit sequences and their semantic and invalidation oracles."""
from dataclasses import dataclass, replace
from random import Random


def generate(seed, count):
    rng = Random(seed)
    edits = []
    while len(edits) < count:
        token = rng.randrange(1000, 1000000)
        changes = [
            ("rename", f"Renamed{token}"), ("move", f"moved/File{token}.kt"),
            ("package", f"routes.n{token}"), ("annotation", f"tag{token}"),
            ("supertype", "Right"), ("argument", rng.choice(["Long", "Int?", "Boolean?", "String?"])),
            ("constructor", f"text{token}"),
        ]
        rng.shuffle(changes)
        route = [("add", f"Route{token}"), *changes, ("visibility", False), ("visibility", True), ("delete", None)]
        # Keep each failure adjacent to its recovery but vary which declarations surround it.
        groups = [
            [("model", token), ("broken", True), ("repair", 7)],
            [("library", f"lib{token}"), ("private", True), ("revert", "base")],
            [("dependency", "second"), ("dependency", None), ("dependency", "first")],
        ]
        rng.shuffle(groups)
        sequence = [[item] for item in route]
        for group in groups:
            sequence.insert(rng.randrange(len(sequence) + 1), group)
        edits.extend({"op": op, "value": value} for group in sequence for op, value in group)
        # Also remove a dependency successfully, with the direct call removed in the same edit.
        edits.extend([{"op": "detach", "value": True}, {"op": "detach", "value": False}])
    result = edits[:count]
    # Do not cut a failure/recovery pair in half when requesting a partial final round.
    if result[-1]["op"] == "broken" or result[-1] == {"op": "dependency", "value": None}:
        result[-1] = {"op": "model", "value": 1000000 + token}
    return result


class InvalidEdit(ValueError):
    """Removing a precondition during reduction invalidated this candidate."""


@dataclass(frozen=True)
class Route:
    name: str
    file: str = "added/Route.kt"
    package: str = "routes.entry"
    annotation: str = "original"
    supertype: str = "Left"
    argument: str = "String"
    constructor: str = "default"
    visibility: bool = True

    def source(self):
        scope = "" if self.visibility else "internal "
        return f'''package {self.package}

import api.Mark
import api.{self.supertype}

@Mark("{self.annotation}")
{scope}class {self.name}(val label: String = "{self.constructor}") : {self.supertype}<{self.argument}> {{
    fun render(suffix: String = "!") = label + suffix
}}
'''

    def describe(self):
        nullable = str(self.argument.endswith("?")).lower()
        return (f"{self.package}.{self.name}/PUBLIC/{self.annotation}/{self.supertype}/"
                f"{self.argument.rstrip('?')}/{nullable}/{self.constructor}!")


@dataclass(frozen=True)
class State:
    route: Route | None = None
    model: int = 7
    broken: bool = False
    library: str = "base"
    ambiguous: bool = False
    dependency: str | None = "first"
    detached: bool = False

    def change(self, edit):
        op, value = edit["op"], edit["value"]
        if self.broken and op != "repair":
            raise InvalidEdit(op)
        if self.dependency is None and op != ("detach" if self.detached else "dependency"):
            raise InvalidEdit(op)
        if op == "add" and not self.route:
            state = replace(self, route=Route(value))
        elif op == "delete" and self.route:
            state = replace(self, route=None)
        elif op in ("model", "broken", "library", "dependency"):
            state = replace(self, **{op: value})
        elif op == "detach" and self.detached != value:
            state = replace(self, dependency=None if value else "first", detached=value)
        elif op == "repair" and self.broken:
            state = replace(self, model=value, broken=False)
        elif op == "private":
            state = replace(self, ambiguous=value)
        elif op == "revert" and self.ambiguous:
            state = replace(self, library=value, ambiguous=False)
        elif self.route and op in ("rename", "move", "package", "annotation", "supertype", "argument", "constructor", "visibility"):
            field = {"rename": "name", "move": "file"}.get(op, op)
            state = replace(self, route=replace(self.route, **{field: value}))
        else:
            raise InvalidEdit(op)
        if state == self:
            raise InvalidEdit(f"no change for {op}")
        return state

    def sources(self):
        model = f"package app\n\nclass Model(val n: Int = {self.model})"
        if self.broken:
            model += ' { private constructor(text: String = "", n: Long = 1L) : this(2) }'
        dependency = f'package api\n\nclass Dependency(val label: String = "{self.library}")'
        if self.ambiguous:
            dependency += ' { private constructor(x: Int = 0, y: Long = 2L) : this("unused") }'
        sources = {"app/Model.kt": model + "\n", "api/Dependency.kt": dependency + "\n"}
        if self.route:
            sources["app/" + self.route.file] = self.route.source()
        return sources

    def expected(self):
        if self.broken or (self.dependency is None and not self.detached):
            return []
        label = "IllegalArgumentException" if self.ambiguous else self.library
        route = self.route.describe() if self.route and self.route.visibility else ""
        external = "detached indexed=false" if self.detached else f"{self.dependency} indexed=true"
        return [f"model={self.model} library={label}", f"external={external}", f"routes=[{route}]"]

    def dirty(self, before):
        # Deleted inputs are not recompiled. Their outputs must disappear instead.
        old = before.sources()
        dirty = {name for name, text in self.sources().items() if old.get(name) != text}
        if self.broken != before.broken:
            dirty.add("app/Construction.kt")
        if self.ambiguous != before.ambiguous:
            dirty.add("app/Library.kt")
        if self.dependency != before.dependency or self.detached != before.detached:
            dirty.add("app/External.kt")
        return sorted(dirty)


def valid(edits):
    state = State()
    try:
        for edit in edits:
            state = state.change(edit)
    except InvalidEdit:
        return False
    return True


def minimize(edits, reproduces):
    """The first failing operation ends the shortest failing prefix. Remove unrelated setup in chunks."""
    width = len(edits) - 1
    while width > 0:
        for start in range(0, len(edits) - 1, width):
            # Extend a cut to the first valid splice, including a dependent recovery if necessary.
            for end in range(min(start + width, len(edits) - 1), len(edits)):
                candidate = edits[:start] + edits[end:]
                if valid(candidate):
                    break
            else:
                continue
            if reproduces(candidate):
                edits = candidate
                width = min(width, len(edits) - 1)
                break
        else:
            width //= 2
    return edits
