"""Generate the same deterministic cross product for plain Kotlin and the plugin."""
from itertools import product
from pathlib import Path
import sys

out = Path(sys.argv[1]) / "scenarios"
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
if sys.argv[2] == "2.5.0":
    (out / "Captured.kt").write_text((out.parent / "context-references/Captured.kt").read_text())
    calls.append("    compareCaptured()")
(out / "Generated.kt").write_text("package cases\n" + "\n".join(classes) +
    "\nsuspend fun matrix() {\n" + "\n".join(calls) + "\n}\n")
