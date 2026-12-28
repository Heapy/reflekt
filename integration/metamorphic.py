"""Check reflection laws on transformed programs without invoking a reference library."""
import argparse
from pathlib import Path
import shutil
import tempfile

from fuzz.build import KOTLIN, ROOT, build, classpath, prepare, run, variants, verify_bytecode
from fuzz.observations import CAUSE, compare, expected
from fuzz.programs import IMPORTS, SURFACES, Fixture, render
from metamorphic_bytecode import check_activation

HERE = Path(__file__).parent / "metamorphic"
EVENTS = {
    "modifiers": "type",
    "lookup": "type,receiver,argument,body",
    "construct": "type,argument",
    "throws.receiver": "type,receiver",
    "throws.argument": "type,receiver,argument",
    "throws.bound-receiver": "receiver",
    "throws.bound-argument": "receiver,argument",
    "bound-suspend": "resume,resume,resume,resume",
    "property": "index",
}
THROWS = {name: CAUSE for name in EVENTS if name.startswith("throws.")}


def sources(folder):
    render(Fixture(()), folder)
    shared = (HERE / "Common.kt").read_text()
    for surface in SURFACES:
        head = f"package generated.p0\n\nimport harness.*\n{IMPORTS[surface]}\n\n"
        if surface == "full":
            parts = [(HERE / "Model.kt").read_text(), shared, (HERE / "Full.kt").read_text()]
        else:
            parts = [shared.replace("::class", "::class.java.asLite"), "fun lite() = common()\n"]
        name = surface.title()
        (folder / f"{name}0.kt").write_text(head + "\n".join(parts))
        (folder / f"{name}.kt").write_text(f"package harness\n\nfun main() = generated.p0.{surface}()\n")


def verify(rows):
    failures = []
    for row in rows:
        _, _, operation, value, _, _, events = row.split("\t")
        target = "-" if operation.startswith("throws.") else "true"
        if value != target or events != EVENTS.get(operation, ""):
            failures.append(f"{operation} violated: {row}")
    return failures


def evaluate(project, version, modes):
    fixture = project / "fixture"
    sources(fixture)
    prepare(project, modes, reference=False)
    build(project, version, modes, reference=False)
    for mode in modes:
        verify_bytecode(project, mode)
        check_activation(project, mode)
    errors = []
    comparisons = 0
    for api in SURFACES:
        baseline = None
        for mode in modes:
            output = run(classpath(project, version, mode, api), api)
            (project / f"{mode}-{api}.tsv").write_text(output)
            rows = expected(fixture, version, api, output, throws=THROWS)
            errors.extend(f"{mode}/{api}: {error}" for error in verify(rows))
            if mode == "disabled":
                baseline = rows
            else:
                for diff in compare(baseline, output):
                    errors.append(f"{mode}/{api}: {diff.operation} changed\n- {diff.expected}\n+ {diff.actual}")
            comparisons += len(rows)
    if errors:
        raise ValueError("\n".join(errors))
    print(f"Kotlin {version}: {comparisons} metamorphic checks in {len(modes)} modes")


def check(version):
    modes = ["disabled", *(m for m in variants() if m != "disabled")]
    with tempfile.TemporaryDirectory(prefix="metamorphic-", dir=ROOT / "build") as directory:
        project = Path(directory)
        try:
            evaluate(project, version, modes)
        except Exception as error:
            folder = ROOT / "build/metamorphic-failures"
            folder.mkdir(exist_ok=True)
            out = Path(tempfile.mkdtemp(prefix=version + "-", dir=folder))
            shutil.copytree(project / "fixture", out / "fixture")
            for pattern in ("*.tsv", "*.bytecode"):
                for file in project.glob(pattern):
                    shutil.copyfile(file, out / file.name)
            (out / "failure.txt").write_text(str(error))
            print(f"Evidence in {out}. Repeat with python3 integration/metamorphic.py --kotlin {version}")
            raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=KOTLIN, default=KOTLIN[-1])
    check(parser.parse_args().kotlin)
