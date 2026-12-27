"""Preserve the fast cross product and derive reproducible, shard-independent fuzz programs."""
from dataclasses import dataclass
from itertools import product
from pathlib import Path
import random
import sys


def matrix(project: Path, version: str):
    out = project / "scenarios"
    classes, calls = [], []
    for i, (base, marked, optional, kind) in enumerate(product(
        ["", " : Root()"], ["", "@Label(1) "], [False, True],
        [("String", '"word"'), ("Int", "3"), ("String?", "null")],
    )):
        typ, value = kind
        default = " = " + value if optional else ""
        classes.append(f'''{marked}class Sample{i}(val entry: {typ}{default}){base} {{
    fun render(suffix: String = "!") = "$entry$suffix"
}}''')
        calls.append(f"    exercise(Sample{i}::class, {value})")
    if version == "2.5.0":
        (out / "Captured.kt").write_text((out.parent / "context-references/Captured.kt").read_text())
        calls.append("    compareCaptured()")
    (out / "Generated.kt").write_text("package cases\n" + "\n".join(classes) +
        "\nsuspend fun matrix() {\n" + "\n".join(calls) + "\n}\n")


FAMILIES = ("hierarchy", "types", "outer", "defaults", "suspend", "access")
WIDTHS = (31, 32, 33, 63, 64, 65)
FEATURES = {
    "hierarchy": ("overload", "override", "interface", "property"),
    "types": ("variance", "bound", "projection", "star", "substitution"),
    "outer": ("nested", "value", "default"),
    "defaults": ("vararg", "secondary"),
    "suspend": ("bound", "throw", "vararg"),
    "access": ("delegate", "internal", "annotation"),
}


@dataclass(frozen=True)
class Program:
    number: int
    family: str
    salt: int
    features: tuple[str, ...]
    depth: int = 0
    arguments: tuple[int, ...] = ()
    supplied: tuple[int, ...] = ()
    nesting: int = 0
    nullable: bool = False
    visibility: str = "public"

    @property
    def key(self):
        return f"p{self.number}"


def seeded(seed: int, number: int) -> Program:
    """Choose a typed recipe by global ordinal. Batch sizes and shard counts never affect it."""
    rng = random.Random(f"reflekt:{seed}:{number}")
    group, offset = divmod(number, len(FAMILIES))
    family = FAMILIES[offset]
    salt = rng.randrange(3, 10_000)
    features = tuple(name for name in FEATURES[family] if group == 0 or rng.randrange(4))
    if family == "hierarchy":
        features += ("dispatch", "read")
    arguments, supplied = (), ()
    if family in ("defaults", "outer"):
        width = WIDTHS[group % len(WIDTHS)] if family == "defaults" else rng.randrange(1, 7)
        arguments = tuple(range(width))
        patterns = (
            lambda i: i in (0, 30, 31, 32, 62, 63, 64),
            lambda i: i != width - 1,
            lambda i: i % 2 == 0,
            lambda i: i != 31,
            lambda i: bool(rng.getrandbits(1)),
        )
        supply = rng.choice(patterns)
        slots = [i for i in arguments if supply(i)]
        rng.shuffle(slots)
        supplied = tuple(slots)
    depth = 1 + (seed + group) % 10 if family == "hierarchy" else 0
    nesting = rng.randrange(1, 5) if family == "types" else 0
    visibility = ("private", "protected", "internal")[group % 3] if family == "access" else "public"
    return Program(number, family, salt, features, depth, arguments, supplied, nesting,
                   family in ("types", "defaults", "suspend") and (group == 0 or bool(rng.getrandbits(1))), visibility)


if __name__ == "__main__":
    matrix(Path(sys.argv[1]), sys.argv[2])
