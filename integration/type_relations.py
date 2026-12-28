"""Cross-check every ordered pair of JVM type literals on both DevKit targets."""
from argparse import ArgumentParser
from collections import Counter
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from compiler_mutation.plan import ROOT, TOOLS, VERSIONS
from compiler_mutation.runner import JVM, execute, normalize
from decision_trace import read_trace
from mode_diagnostics import diagnostics

SOURCES = ROOT / "integration/type_relations"
OUT = ROOT / "build/type-relations"
OPERATIONS = ("isSubtypeOf", "isSupertypeOf")


def literals():
    primitives = "String Byte Short Int Long Float Double Boolean Char".split()
    for name in primitives:
        yield name
        yield name + "?"
    yield from "Any Any? Number Number? CharSequence Constable ConstantDesc IntArray".split()
    for owner in ("List", "MutableList", "Array"):
        yield f"{owner}<List<*>>"
        yield f"{owner}<List<Any?>>"
    for owner in ("Array", "ArrayList", "List", "MutableList"):
        for arg in ("*", "Any?", "Number", "Int", "Int?"):
            yield f"{owner}<{arg}>?"

    # Group declarations by which use-site projections Kotlin accepts.
    read = ("List Iterable MutableIterable Collection AbstractList AbstractCollection Sequence "
            "Set Map.Entry AbstractMap Map ListIterator Iterator MutableIterator").split()
    both = ("MutableList MutableCollection Array ArrayList java.util.AbstractList AbstractMutableList "
            "java.util.Vector java.util.LinkedList MutableSet HashSet ArrayDeque MutableMap.MutableEntry "
            "MutableMap HashMap MutableListIterator").split()
    for owner in read + both:
        args = "* Any Any? Int Int? Number Number?".split() + ["out Number", "out Number?", "out Int"]
        if owner in both:
            args += ["in Int", "in Number?", "in Any?"]
        for arg in args:
            yield f"{owner}<{arg}, {arg}>" if "Map" in owner else f"{owner}<{arg}>"

    for owner in ("List", "MutableList", "ArrayList", "AbstractMutableList", "java.util.AbstractList",
                  "java.util.Vector", "ArrayDeque", "java.util.ArrayDeque"):
        for arg in ("Nothing?", "Any", "Any?", "Number", "Number?", "Int", "Int?", "String", "String?",
                    "Collection<CharSequence>", "Collection<CharSequence?>", "List<String>", "List<String>?",
                    "List<String?>", "List<String?>?", "List<*>", "MutableList<String?>?", "Array<out Number>?",
                    "Array<Int>?", "Array<Int?>?", "Array<*>", "Void?"):
            yield f"{owner}<{arg}>"
            if owner != "List":
                yield f"{owner}<out {arg}>"

    for owner in ("ArrayList", "List", "MutableList", "MutableCollection", "java.util.AbstractList",
                  "java.util.Vector", "AbstractMutableList", "ArrayDeque", "java.util.ArrayDeque",
                  "HashSet", "MutableSet", "java.util.AbstractSet", "Array"):
        yield f"{owner}<*>"
        for arg in ("Nothing?", "Nothing", "Any?", "Number", "Int?", "Void?", "Void"):
            if owner == "Array" and arg.startswith("Nothing"):
                continue
            for variance in ([""] if owner == "List" else ["", "in ", "out "]):
                yield f"{owner}<{variance}{arg}>"
    for suffix in ("", "?"):
        yield f"Comparable<*>{suffix}"
        for arg in primitives + ["Any", "CharSequence", "Number", "Nothing", "Void", "Comparable<Int>"]:
            for variance in ("", "in "):
                yield f"Comparable<{variance}{arg}>{suffix}"
                yield f"Comparable<{variance}{arg}?>{suffix}"


def tokens():
    names = list(dict.fromkeys(literals()))
    if len(names) != 931:
        raise ValueError(f"Unexpected type corpus size {len(names)}")
    return names


def generate(names):
    body = ",\n".join(f"typeOf<{name}>()" for name in names)
    return ("package relations\nimport java.lang.constant.Constable\nimport java.lang.constant.ConstantDesc\n"
            f"import kotlin.reflect.typeOf\nfun tokens() = listOf(\n{body}\n)\n")


def decode(output, names):
    rows = output.splitlines()
    if len(rows) != len(names):
        raise ValueError(f"Expected {len(names)} rows, got {len(rows)}")
    result = []
    for index, row in enumerate(rows):
        if not re.fullmatch(rf"{index} [01]{{{len(names)}}}", row):
            raise ValueError(f"Invalid or missing result row for {names[index]}")
        result.append(row.split()[1])
    return result


def compare(names, expected, actual):
    for source, left, right in zip(names, expected, actual, strict=True):
        if left != right:
            index = next(i for i, (a, b) in enumerate(zip(left, right, strict=True)) if a != b)
            raise ValueError(f"{source} <: {names[index]} expected {left[index]}, got {right[index]}")


def verify_oracle(names, rows):
    # Pin both outcomes for each of the three known regression families.
    checks = [
        ("ArrayList<out Number?>", "List<Number>", "1"), ("ArrayList<Number?>", "List<Number>", "0"),
        ("MutableList<*>", "MutableList<in Nothing>", "1"), ("MutableList<*>", "MutableList<in Nothing?>", "0"),
        ("Int", "Comparable<Int>", "1"), ("String", "Comparable<CharSequence>", "0"),
    ]
    for left, right, expected in checks:
        if rows[names.index(left)][names.index(right)] != expected:
            raise ValueError(f"Unexpected Full result for {left} <: {right}")


def verify_trace(log):
    log = normalize(log)
    decisions = read_trace(log)
    source = SOURCES / "Reflection.kt"
    expected = Counter()
    for number, line in enumerate(source.read_text().splitlines(), 1):
        for op in OPERATIONS:
            if f".{op}(" in line:
                signature = f"KOTLIN|kotlin.reflect.full|kotlin.reflect.KType|FUNCTION|{op}|0|kotlin.reflect.KType|kotlin.Boolean|false"
                expected[source.name, number, line.index(op) + 1, signature, "Indexed", True] += 1
    calls = Counter((d.file, d.line, d.column, d.operation, d.route, d.risk) for d in decisions)
    if calls != expected or expected.total() != len(OPERATIONS):
        raise ValueError(f"Unexpected type operations {calls}")
    sites = Counter((d.source, d.line, d.column, d.operation.split("|")[4], "indexed operation may require JVM fallback")
                    for d in decisions)
    if sites != Counter(diagnostics(log, "REPORT")):
        raise ValueError("The dynamic fallback diagnostics do not match both KType sites")


def verify_bytecode(code):
    calls = re.findall(r"invokestatic\s+#\d+\s+// Method io/heapy/reflekt/runtime/(\w+\.indexedIs\w+:\S+)", code)
    expected = Counter(f"ClassOperationsKt.indexedIs{kind}:(Lkotlin/reflect/KType;Lkotlin/reflect/KType;)Z"
                       for kind in ("SubtypeOf", "SupertypeOf"))
    if Counter(calls) != expected or "kotlin/reflect/full/" in code:
        raise ValueError(f"Missing or incomplete type rewrites {calls}")


def verify_runtime(path):
    for entry in path.split(os.pathsep):
        with ZipFile(entry) as archive:
            for name in archive.namelist():
                if name.startswith(("kotlin/reflect/full/", "kotlinx/reflect/lite/", "io/heapy/reflekt/fallback/")) or \
                        name == "META-INF/services/io.heapy.reflekt.platform.PlatformFallback":
                    raise ValueError(f"Unexpected reflection provider {name} in {entry}")


def verify_control(mode, control):
    if mode == "lowered":
        if (control.returncode != 1 or control.stdout or
                "UnsupportedOperationException: No Reflekt metadata" not in control.stderr or
                ".indexedIsSubtypeOf(" not in control.stderr):
            raise ValueError(f"Expected missing metadata for the foreign type, got {control}")
    elif control.returncode or control.stdout.strip() != ("true" if mode in ("full", "fallback") else "null"):
        raise ValueError(f"Unexpected {mode} control {control}")


def verify_partial(mode, output):
    # Unknown declarations may have narrower bounds. A disproven sibling still decides the result.
    unknown = {"core": "null", "lowered": "missing"}.get(mode)
    expected = [
        f"class {unknown or 'true'}", f"enum {unknown or 'true'}", f"star {unknown or 'true'}",
        f"in {unknown or 'true'}", f"specific {unknown or 'false'}", "top true",
        "first false", "last false", f"possible {unknown or 'true'}", "firstVariance false", "lastVariance false",
    ]
    if output.splitlines() != expected:
        raise ValueError(f"Unexpected {mode} partial relations {output!r}")


def run_version(version, cp, plugin, names, work):
    verify_runtime(cp["runtime"])
    out = OUT / version
    out.mkdir(parents=True, exist_ok=True)
    literal_file = work / "Tokens.kt"
    literal_file.write_text(generate(names))
    common = work / "common"

    def compile_to(dest, path, *sources, lowered=False):
        log = out / (dest.name + "-compile.log")
        args = [*JVM, "-Xmx1g", "-cp", cp["compiler"], "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xverify-ir=error", "-d", dest]
        if lowered:
            args.append(f"-Xplugin={plugin}")
            for option in ("mode=REPORT", "rewriteReflection=true", "jvmIndex=true", "traceDecisions=true"):
                args.extend(["-P", "plugin:io.heapy.reflekt:" + option])
        if execute([*args, "-classpath", path, *sources], log, 120):
            raise ValueError(f"Compilation failed, see {log}")
        if lowered:
            verify_trace(log.read_text())

    compile_to(common, cp["runtime"], literal_file, SOURCES / "Matrix.kt", SOURCES / "Core.kt")
    for mode in ("full", "core", "lowered", "fallback"):
        folder = work / ("lowered" if mode == "fallback" else mode)
        lowered = mode == "lowered"
        if mode in ("full", "lowered"):
            paths = [str(common), cp["full"]] + ([cp["runtime"], cp["dsl"]] if lowered else [])
            compile_to(folder, os.pathsep.join(paths), SOURCES / "Reflection.kt", lowered=lowered)
        if lowered:
            code = subprocess.check_output(["javap", "-p", "-c", "-classpath", folder, "relations.ReflectionKt"],
                                           text=True, timeout=30)
            (out / "bytecode.txt").write_text(code)
            verify_bytecode(code)
        path = os.pathsep.join([str(folder), str(common), cp["full" if mode == "full" else "runtime"]])
        if mode == "fallback":
            # Use exactly the lowered classes from the stdlib-only run.
            path += os.pathsep + cp["full"] + os.pathsep + cp["fallback"]
        target = "relations.CoreKt" if mode == "core" else "relations.ReflectionKt"
        command = ["java", "-XX:ActiveProcessorCount=2", "-Xmx512m", "-Xverify:all", "-cp", path, target]
        control = subprocess.run([*command, "foreign"], text=True, capture_output=True, timeout=30)
        (out / (mode + "-foreign.log")).write_text(control.stdout + control.stderr)
        verify_control(mode, control)
        partial = subprocess.check_output([*command, "partial"], text=True, timeout=30)
        (out / (mode + "-partial.txt")).write_text(partial)
        verify_partial(mode, partial)
        output = out / (mode + ".txt")
        with output.open("w") as stream:
            subprocess.run(command, stdout=stream, timeout=180, check=True)
        rows = decode(output.read_text(), names)
        if mode == "full":
            verify_oracle(names, rows)
            oracle = rows
        else:
            compare(names, oracle, rows)
        print(f"Kotlin {version} {mode} passed {len(names) ** 2:,} pairs", flush=True)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--inputs", type=Path, default=TOOLS / "build/type-relations.json")
    parser.add_argument("--kotlin", choices=VERSIONS)
    args = parser.parse_args()
    versions = [args.kotlin] if args.kotlin else VERSIONS
    for version in versions:
        if (OUT / version).exists():
            shutil.rmtree(OUT / version)
    inputs = json.loads(args.inputs.read_text())
    names = tokens()
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "types.txt").write_text("\n".join(names) + "\n")
    for version in versions:
        with TemporaryDirectory(dir=OUT) as work:
            run_version(version, inputs[version], Path(inputs[version]["plugin"]), names, Path(work))


if __name__ == "__main__":
    main()
