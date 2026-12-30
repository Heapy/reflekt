"""Compare each optional compiler transformation with that transformation disabled in isolation."""
import argparse
from contextlib import ExitStack
from difflib import unified_diff
import json
import os
from pathlib import Path
import random
import re
from statistics import median
from zipfile import ZipFile

from benchmark import PROFILES, cold, prepare_api
from benchmark_inputs import consumer, inputs, verify_inputs
from benchmark_matrix import OUTPUT, jmh
from benchmark_scale import build, footprint, write_model
from optimization_matrix import PASSES

CONTROL = "ENABLED"
BUILDS = (CONTROL, "SHARED_REFERENCES", "COMPACT_METADATA")
SCALE = {"standard": (500, 7), "quick": (100, 3), "smoke": (3, 1)}


def operations(disabled):
    selected = set().union(*PASSES.values()) if disabled == CONTROL else PASSES[disabled]
    return {(name, None) for name in selected}


def verify_probes(project, disabled):
    """compare.sh validates the Full oracle and the intentional differences on each runtime classpath."""
    specific = ("context ", "context-", "direct-alias ", "direct-revoked ", "checked-grant ",
                "enum entries ", "suspend masks ", "revoked defaults ", "typed-denied ",
                "F16 ", "F17 ", "projected-vararg ", "projected-storage ", "projected-nested ",
                "static-accessor ", "private dynamic ", "java unindexed ", "external type annotations ")
    path = project / f"no-{disabled}.log"
    output = path.read_text().splitlines(keepends=True)
    passes = ",".join(sorted(disabled_passes(disabled)))
    markers = [f"Probe runtime full={full} disabled={passes}\n" for full in ("false", "true")]
    if [line for line in output if line.startswith("Probe runtime ")] != markers:
        raise ValueError(f"{path.name} requires both probe classpaths with {disabled} disabled")
    boundary = output.index(markers[1])
    for suffix, full, lines in (("", "false", output[:boundary]), ("-full", "true", output[boundary:])):
        for control, prefixes in (("oracle.txt", ("case ",)), (f"probe{suffix}.log", specific)):
            expected = (project / control).read_text().splitlines(keepends=True)
            if control != "oracle.txt":
                marker = f"Probe runtime full={full} disabled=none\n"
                if [line for line in expected if line.startswith("Probe runtime ")] != [marker]:
                    raise ValueError(f"{control} requires the enabled probe with full={full}")
                expected = [line for line in expected if line.startswith(prefixes)]
            for prefix in prefixes:
                if not any(line.startswith(prefix) for line in expected):
                    raise ValueError(f"{control} is missing {prefix!r} results")
            actual = [line for line in lines if line.startswith(prefixes)]
            if actual != expected:
                raise ValueError("".join(unified_diff(expected, actual, control, path.name)))


def disabled_passes(disabled):
    if disabled not in {CONTROL, "all", *PASSES}:
        raise ValueError(f"Unknown optimization {disabled}")
    if disabled == CONTROL:
        return set()
    return set(PASSES) if disabled == "all" else {disabled}


def verify_lite(disabled, text):
    """Verify the indexed Item literal separately from mandatory folds in unrelated code."""
    off = disabled_passes(disabled)
    example = text.partition("class lite.ExampleKt {")[2].partition("\n}")[0]
    literal = example.partition("boolean literal();")[2].partition("\n\n")[0]
    if "ireturn" not in literal:
        raise ValueError(f"{disabled} missing Lite literal()")
    folded = "CONSTANT_FOLDING" not in off
    fused = "MEMBER_LOOKUP_FUSION" not in off
    for token, code, present in (
        ("iconst_1", literal, folded),
        ("class lite/Item", literal, not folded),
        ("io/heapy/reflekt/lite/LiteKt.liteClass:", literal, not folded),
        ("kotlinx/reflect/lite/KClass.isData:", literal, not folded),
        ("io/heapy/reflekt/lite/LiteKt.liteSingleMember:", example, fused),
    ):
        if (token in code) != present:
            raise ValueError(f"{disabled} Lite expected {token!r} presence={present}")
    if not fused and "kotlinx/reflect/lite/KClass.getMembers:" not in example:
        raise ValueError(f"{disabled} missing unfused Lite members lookup")


def provider_method(name):
    # The JVM's CONSTANT_Utf8_info carries an exact byte length. A different bridge
    # sharing a prefix cannot prove that the generated provider uses this one.
    return b"\x01" + len(name).to_bytes(2, "big") + name.encode("ascii")


def verify_object_instance(disabled, fast, direct):
    """Local has a replaceable annotation. Both paths use the operation token."""
    method = fast.partition("boolean staticReflection();")[2].partition("\n\n")[0]
    code = []
    for opcode, rest in re.findall(r"^ *\d+: +(\w+)(.*)$", method, re.MULTILINE):
        symbol = rest.partition("// ")[2].partition(":")[0]
        code.append(("ldc" if opcode == "ldc_w" else opcode, symbol))
    operation = ("getstatic", "Field io/heapy/reflekt/model/ClassOperation.OBJECT_INSTANCE")
    field = ("getstatic", "Field demo/Local.INSTANCE")
    expected = [
        ("ldc", "class demo/Local"),
        ("invokestatic", "Method kotlin/jvm/internal/Reflection.getOrCreateKotlinClass"),
        operation,
    ]
    if direct:
        expected.extend([
            ("ldc", f"int {1 << 19}"),  # CLASS_ANNOTATION_LOOKUP
            ("invokestatic", "Method io/heapy/reflekt/index/ClassAnnotationLookupKt.prepareClassQuery"),
            field,
        ])
    else:
        expected.extend([
            ("invokestatic", "Method io/heapy/reflekt/runtime/ClassOperationsKt.indexedClassValue"),
            ("checkcast", "class demo/Local"),
        ])
    expected.extend([field, ("if_acmpne", "")])
    start = code.index(operation) - 2 if operation in code else -1
    if fast.count("ClassOperation.OBJECT_INSTANCE:") != 1 or code[start:start + len(expected)] != expected:
        raise ValueError(f"{disabled} expected OBJECT_INSTANCE on Local with direct={direct}")


def verify_code(disabled, text, providers, *, consumer=False):
    """Reject controls in which the compiled workload did not take the intended path."""
    off = disabled_passes(disabled)
    if consumer:
        text, _, fast = text.partition("class demo.FastPathKt")
        fast, _, construction = fast.partition("class cases.DirectConstructionKt")
        if not fast.strip() or not construction.strip():
            raise ValueError(f"{disabled} missing literal invocation fixtures")
    _, separator, literals = text.partition("class perf.LiteralsKt")
    if not separator or not providers:
        raise ValueError(f"{disabled} missing test inputs")
    fused = "MEMBER_LOOKUP_FUSION" not in off
    literal = "DIRECT_INVOCATION" not in off
    direct = fused and literal
    compact = "COMPACT_METADATA" not in off
    shared = "SHARED_REFERENCES" not in off
    checks = [
        ("indexedSingleMember:", text, fused),
        ("indexedMemberTarget:", text, direct),
        ("indexedSingleConstructor:", text, fused),
        ("indexedConstructorTarget:", text, direct),
        ("indexedClassFlag:", literals, "CONSTANT_FOLDING" in off),
        ("indexedClassValue:", literals, "QUERY_SPECIALIZATION" in off),
        ("anewarray", literals, False),
        (provider_method("sharedFunctionReference"), providers, shared),
        (provider_method("sharedFunction"), providers, False),
        (provider_method("addPlain"), providers, compact),
        (provider_method("addShared"), providers, compact and shared),
        (provider_method("plainClass"), providers, compact),
        (provider_method("addAnyMethod"), providers, compact),
    ]
    if consumer:
        # Literal construction, factory and type operations are independent of lookup fusion.
        verify_object_instance(disabled, fast, literal)
        checks.extend([
            ('cases/WorkingDefault."<init>":', construction, literal),
            ("ClassOperation.CREATE_INSTANCE:", construction, not literal),
            ('demo/Empty."<init>":', fast, literal),
            ("ClassOperation.CREATE_INSTANCE:", fast, not literal),
            ("ReflektKt.constructorFor:", fast, not literal),
            ("KClass.isInstance:", fast, not literal),
            ("indexedSafeCast:", fast, not literal),
        ])
    for token, code, present in checks:
        if (token in code) != present:
            raise ValueError(f"{disabled} expected {token!r} presence={present}")


def prepare(project, disabled, published):
    directory = OUTPUT / disabled
    directory.mkdir(parents=True, exist_ok=True)
    if disabled != CONTROL:
        with (project / "gradle.properties").open("a") as out:
            out.write(f"\ndisabledOptimizations={disabled}\n")
    cp, size = prepare_api(project, "reflekt", matrix="passes", output=directory, published=published)
    text = (directory / "reflekt.bytecode.txt").read_text()
    with ZipFile(cp.split(os.pathsep)[0]) as jar:
        providers = b"".join(jar.read(n) for n in jar.namelist() if n.startswith("perf/ReflektIndex_"))
    verify_code(disabled, text, providers)
    return cp, size


def compilation(projects, profile, published):
    count, repeats = SCALE[profile]
    results = {}
    for key in BUILDS:
        results[key] = {"clean": [], "incremental": []}
        source = projects[key] / "scale/src/main/kotlin"
        for i in range(1, count):
            write_model(source, f"Extra{i}")
    order = list(BUILDS)
    shuffle = random.Random(42)
    for trial in range(repeats + 1):
        shuffle.shuffle(order)
        for key in order:
            project = projects[key]
            source = project / "scale/src/main/kotlin"
            write_model(source, "Sample")
            baseline, clean = build(project, "reflekt", True, None, results[key], published)
            size = footprint(baseline[0], "reflekt", count)
            write_model(source, "Sample", True)
            _, delta = build(project, "reflekt", False, None, results[key], published)
            if results[key].setdefault("size", size) != size:
                raise RuntimeError(f"Unstable build output for {key}")
            print(f"{key} trial {trial}, Kotlin {clean['kotlinMs']:.0f} ms clean, {delta['kotlinMs']:.0f} ms incremental")
            if trial:
                results[key]["clean"].append(clean)
                results[key]["incremental"].append(delta)
    return results


def summary(report):
    count, repeats = SCALE[report["profile"]]
    lines = ["# Isolated compiler optimizations", "",
             f"Revision {report['revision']}, {report['profile']} run, dirty checkout {report['dirty']}.",
             "Each row disables one transformation. The control enables all transformations. "
             "Only standard runs on a clean checkout are suitable for comparisons.", "",
             "| Disabled | Operation | Enabled ns/op | Disabled ns/op | Enabled B/op | Disabled B/op |",
             "| --- | --- | ---: | ---: | ---: | ---: |"]
    def time(row):
        ci = row["forkCI95"]
        return f"{row['ns']:.2f}" + ("" if ci is None else f" ± {ci:.2f}")
    results = {(r["engine"], r["operation"]): r for r in report["results"]}
    for key, names in PASSES.items():
        for name in names:
            on, off = results[CONTROL, name], results[key, name]
            lines.append(f"| {key} | {name} | {time(on)} | {time(off)} | {on['bytes']:.1f} | {off['bytes']:.1f} |")
    lines += ["", f"Median Kotlin compilation across {repeats} trials with {count} classes after one warm-up. "
              "First use is the median for the single-class constructor in fresh JVMs.", "",
              "| Disabled | Clean ms | Edit ms | Compressed index KiB | First use ms |",
              "| --- | ---: | ---: | ---: | ---: |"]
    for key, row in report["builds"].items():
        clean, edit = [median(r["kotlinMs"] for r in row[m]) for m in ("clean", "incremental")]
        first = median(s["firstUseMs"] for s in report["cold"][key])
        lines.append(f"| {'None' if key == CONTROL else key} | {clean:.0f} | {edit:.0f} | "
                     f"{row['size']['indexCompressedBytes']/1024:.1f} | {first:.1f} |")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--profile", choices=PROFILES, default="standard")
    mode.add_argument("--verify-consumer", nargs=2, metavar=("PROJECT", "DISABLED"),
                      help="Check integration output and bytecode without running benchmarks")
    mode.add_argument("--verify-lite", type=Path, metavar="PROJECT",
                      help="Check the optimized and disabled Lite fixture bytecode")
    args = parser.parse_args()
    if args.verify_lite:
        verify_lite(CONTROL, (args.verify_lite / "lite-true.bytecode").read_text())
        verify_lite("all", (args.verify_lite / "lite-disabled.bytecode").read_text())
        return
    if args.verify_consumer:
        project, disabled = args.verify_consumer
        classes = Path(project) / "app/build/classes/kotlin/main/demo"
        providers = b"".join(p.read_bytes() for p in classes.glob("ReflektIndex_*.class"))
        verify_code(disabled, (Path(project) / f"no-{disabled}.txt").read_text(), providers, consumer=True)
        verify_lite(disabled, (Path(project) / f"no-{disabled}-lite.bytecode").read_text())
        verify_probes(Path(project), disabled)
        return
    profile = args.profile
    report = dict(**inputs(), profile=profile, settings=PROFILES[profile], artifacts={}, results=[])
    with ExitStack() as stack:
        projects = {key: stack.enter_context(consumer("opt-")) for key in (CONTROL, *PASSES)}
        paths = {}
        for key, project in projects.items():
            paths[key], report["artifacts"][key] = prepare(project, key, report["published"])
        report["cold"] = cold({key: (paths[key], "perf.FirstUse") for key in BUILDS}, PROFILES[profile][-1])
        report["builds"] = compilation(projects, profile, report["published"])
        order = list(paths)
        random.Random(42).shuffle(order)
        for key in order:
            verify_inputs(report)
            report["results"].extend(jmh(paths[key], "passes", key, 1, profile, OUTPUT / key, operations(key)))
    verify_inputs(report)
    (OUTPUT / "measurements.json").write_text(json.dumps(report, indent=2, allow_nan=False))
    (OUTPUT / "summary.md").write_text(summary(report))


if __name__ == "__main__":
    main()
