"""Verify the paired ArgumentCount workload in the live check and again during evidence replay."""
import re
import shutil
import subprocess

from benchmark import JAVA
from benchmark_matrix import arities
from borrowed_checks import handle

PROBE = "perf.ArityProbe"


def install(project, source):
    dest = project / "api-benchmarks/src/main"
    if (dest / "kotlin/perf/Arity.kt").exists():
        raise ValueError("Arity workload already present")
    for group, name in (("calls", "ArgumentCount"), ("arity", "ArityProbe")):
        path = f"java/perf/{name}.java"
        if (dest / path).exists():
            raise ValueError(f"{name} already present")
        shutil.copyfile(source / group / path, dest / path)
    arities(project, paired=True)


def validate_setup(stdout, key, engine, cases):
    lines = stdout.splitlines()
    if len(lines) != 2 * len(cases):
        raise ValueError("Missing or repeated Kotlin arity checks")
    owners = {}
    for i, case in enumerate(cases):
        for j, value in enumerate((1234, -31)):
            n, owner, arg, result = lines[2 * i + j].split()
            if engine != "reflekt":
                valid = owner == handle(key, engine)
            elif key == "after" and int(case) < 2:
                valid = owner == "io.heapy.reflekt.invocation.SharedFunction"
            else:
                valid = re.fullmatch(r"perf\.ReflektIndex_[0-9a-f]+\$register\$\d+\$\d+", owner)
            if (not valid or n != case or arg != str(value) or result != str(456 + int(case) * value)
                    or owners.setdefault(case, owner) != owner):
                raise ValueError(f"Unexpected {key} {engine} arity {case} handle or result")
    return owners


def instructions(text):
    """Retain every opcode and relevant operand, ignoring constant-pool indices and byte offsets."""
    result = {}
    for pos, op, detail in re.findall(r"^\s*(\d+):\s+([a-z]\w*)(.*)$", text, re.MULTILINE):
        if op in ("bipush", "goto"):
            op += " " + detail.strip()
        elif op in ("getfield", "putstatic", "anewarray", "checkcast", "invokevirtual", "invokestatic", "invokeinterface"):
            op += " " + detail.partition("// ")[2].partition(" ")[2]
        if int(pos) in result:
            raise ValueError(f"Duplicate bytecode offset {pos}")
        result[int(pos)] = op
    return result


def verify_calls(code, key, engine):
    # Check every switch arm independently. Counting arrays across the whole method can hide a reused one.
    head, _, body = code.partition("public final int invoke(int);")[2].partition("\n\n")[0].partition("}")
    labels = re.findall(r"^\s*(\d+|default):\s+(\d+)$", head, re.MULTILINE)
    if (list(instructions(head).values()) != ["aload_0", "getfield count:I", "tableswitch"]
            or [name for name, _ in labels] != [*map(str, range(11)), "default"]):
        raise ValueError("Expected Kotlin ArgumentCount arms 0..10")
    ops = instructions(body)
    end, = [pos for pos, op in ops.items() if op == "ireturn"]
    starts = [int(offset) for _, offset in labels]
    for count, (start, stop) in enumerate(zip(starts, starts[1:])):
        if start not in ops:
            raise ValueError(f"Missing Kotlin switch target for arity {count}")
        verify_arm([op for pos, op in ops.items() if start <= pos < stop], count, end, key, engine)


def number(n):
    return f"iconst_{n}" if n <= 5 else f"bipush {n}"


def array_call(slots, key, engine):
    api = "kotlinx/reflect/lite" if engine in ("lite", "reflektLite") else "kotlin/reflect"
    resolver = "DetailsKt" if key == "before" else "resolution/CallableResolverKt"
    expected = ["aload_0", f"getfield method:L{api}/KCallable;"]
    if engine == "reflekt":
        expected.append(f"invokestatic io/heapy/reflekt/{resolver}.indexedCallable:(L{api}/KCallable;)L{api}/KCallable;")
    expected += [number(len(slots)), "anewarray java/lang/Object", "astore_2"]
    for n, value in enumerate(slots):
        expected += ["aload_2", number(n), *value, "aastore"]
    return expected + ["aload_2", f"invokeinterface {api}/KCallable.call:([Ljava/lang/Object;)Ljava/lang/Object;"]


def verify_arm(arm, count, end, key, engine):
    slots = [["aload_0", "getfield target:Lperf/Methods;"]]
    slots += [["iload_1", "invokestatic java/lang/Integer.valueOf:(I)Ljava/lang/Integer;"]] * count
    expected = array_call(slots, key, engine)
    expected += ["dup", "ldc",
                 "invokestatic kotlin/jvm/internal/Intrinsics.checkNotNull:(Ljava/lang/Object;Ljava/lang/String;)V",
                 "checkcast java/lang/Integer", "invokevirtual java/lang/Integer.intValue:()I", f"goto {end}"]
    if arm != expected:
        raise ValueError(f"Unexpected {key} {engine} Kotlin array or call for arity {count}")


def verify_route(code, key, engine):
    verify_calls(code, key, engine)

    def body(signature):
        return code.partition(signature)[2].partition("\n\n")[0].partition("\n}")[0]

    lookup = body("public perf.Arity(int);")
    driver = list(instructions(body("public int invoke();")).values())
    jmh = body("public static void invoke_avgt_jmhStub(")
    mx = list(instructions(body("private static void lambda$main$0(perf.ArgumentCount);")).values())
    if (lookup.count("Field target:Lperf/Methods;") != 2 or lookup.count("perf/ApiKt.mirror:") != 1
            or lookup.count("kotlin/jvm/internal/Intrinsics.checkNotNull:") != int(engine == "reflekt")
            or ("indexedClassValue:" in lookup) != (engine == "reflekt")
            or ("KClass.getMembers:" in lookup) != (engine != "reflekt")
            or ("LiteKt.liteClass:" in code) != (engine == "reflektLite")
            or ("getLiteKClass:" in code) != (engine == "lite")
            or "java/lang/Class.getName:" not in body("public final java.lang.String owner();")
            or code.count("perf/Arity.owner:") != 2 or code.count("perf/ArgumentCount.setup:") != 1
            or driver != ["aload_0", "getfield calls:Lperf/Arity;", "aload_0", "getfield input:I",
                          "invokevirtual perf/Arity.invoke:(I)I", "ireturn"]
            or jmh.count("ArgumentCount_jmhType.invoke:()I") != 1 or "ArgumentCount_jmhType.setup:()V" not in code
            or mx != ["aload_0", "invokevirtual perf/ArgumentCount.invoke:()I", "putstatic perf/AllocationProbe.result:I", "return"]
            or "perf/AllocationProbe.run:" not in body("public static void main(java.lang.String[]);")):
        raise ValueError(f"Unexpected {key} {engine} Kotlin arity route")


def verify_archive(folder, key, engine, cases):
    verify_route((folder / f"{engine}.arity.txt").read_text(), key, engine)
    return validate_setup((folder / f"{engine}.setup.txt").read_text(), key, engine, cases)


def check(cp, key, engine, cases, folder):
    classes = ["perf.ArgumentCount", "perf.Arity", PROBE, "perf.ApiKt", "perf.jmh_generated.ArgumentCount_invoke_jmhTest"]
    bytecode = subprocess.check_output(["javap", "-c", "-p", "-classpath", cp, *classes], text=True)
    (folder / f"{engine}.arity.txt").write_text(bytecode)
    out = subprocess.check_output([*JAVA, "-cp", cp, PROBE, "--check", *cases], text=True, timeout=180)
    (folder / f"{engine}.setup.txt").write_text(out)
    verify_archive(folder, key, engine, cases)
