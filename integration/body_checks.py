"""Untimed checks for Java Object[] and Kotlin varargs reaching both wide GeneratedFunction paths."""
import re
import subprocess

from arity_checks import array_call, instructions, number
from benchmark import JAVA
from benchmark_inputs import fingerprint
from borrowed_checks import handle


def validate_setup(stdout, key, engine, cases):
    owners = {}
    expected = []
    indexed = key == "after" and engine.startswith("reflekt")
    for case in cases:
        ctor = "Ctor" in case
        ten = case.endswith("Ctor10")
        optional = case.endswith("Default3")
        owner = "kotlin.reflect.jvm.internal.KotlinKConstructor" if ctor and engine == "full" else handle(key, engine)
        owners[case] = owner
        name = "<init>" if ctor else "default3" if optional else "checked3"
        checked = str(name == "checked3").lower() if indexed else "-"
        # The immediate callee of GeneratedFunction.invoke distinguishes eager from deferred validation.
        frame = "-"
        if indexed:
            frame = (r"perf\.ReflektIndex_[a-f0-9]+\.register\$lambda[\d$]+" if checked == "true" else
                     r"io\.heapy\.reflekt\.invocation\.ArgumentBinderKt\.validateArguments")
        for x in (1234, -31):
            total = 55 * x + 330 if ten else 10 * x + 20 if ctor else 9 * x + 37
            prefix = f"{case} {owner} {name} {10 if ten else 4} {str(optional).lower()} {checked} {x} {total} "
            expected.append(re.escape(prefix + str(case.startswith("kotlin")).lower()) + " " + frame)
    if not re.fullmatch("\n".join(expected), stdout.removesuffix("\n")):
        raise ValueError(f"Unexpected {key} {engine} body, validation site or call result: {stdout}")
    return owners


def verify_driver(code, engine):
    api = "kotlinx/reflect/lite" if engine in ("lite", "reflektLite") else "kotlin/reflect"
    ops = instructions(code)
    positions = list(ops)
    if (len(ops) != 15 or not re.search(rf"\bifeq\s+{positions[9]}$", code, re.MULTILINE)
            or list(ops.values()) != [
                "aload_0", "getfield fresh:Z", "ifeq", "aload_0", "getfield route:Lperf/BodyRoute;",
                "aload_0", "getfield input:I", "invokevirtual perf/BodyRoute.fresh:(I)Ljava/lang/Object;",
                f"goto {positions[-1]}", "aload_0", f"getfield method:L{api}/KCallable;", "aload_0",
                "getfield arguments:[Ljava/lang/Object;",
                f"invokeinterface {api}/KCallable.call:([Ljava/lang/Object;)Ljava/lang/Object;", "areturn"]):
        raise ValueError(f"Unexpected {engine} array ownership or dispatch in BodyCalls.invoke")


def verify_fresh(code, key, engine):
    head, _, body = code.partition("}")
    labels = re.findall(r"^\s*(\d+|default):\s+(\d+)$", head, re.MULTILINE)
    if (list(instructions(head).values()) != ["aload_0", "getfield shape:I", "tableswitch"]
            or [label for label, _ in labels] != ["0", "1", "default"]):
        raise ValueError("Missing constructor or member switch arm")
    ops = instructions(body)
    end, = [pos for pos, op in ops.items() if op == "areturn"]
    starts = [int(offset) for _, offset in labels]
    for i, (start, stop) in enumerate(zip(starts, starts[1:] + [end])):
        slots = [["iload_1", *([number(n), "iadd"] if n else []),
                  "invokestatic java/lang/Integer.valueOf:(I)Ljava/lang/Integer;"] for n in range(10 if i == 1 else 4)]
        if i == 2:
            slots[0] = ["aload_0", "getfield target:Lperf/Four;"]
        expected = array_call(slots, key, engine) + ([f"goto {end}"] if i < 2 else [])
        if start not in ops or expected != [op for pos, op in ops.items() if start <= pos < stop]:
            raise ValueError(f"Unexpected {key} {engine} Kotlin call or vararg array in arm {i}")


def verify_route(code, key, engine):
    def body(signature):
        return code.partition(signature)[2].partition("\n\n")[0].partition("\n}")[0]

    verify_driver(body("public java.lang.Object invoke();"), engine)
    verify_fresh(body("public final java.lang.Object fresh(int);"), key, engine)
    lookup = body("public perf.BodyRoute(int);")
    ctor = ".indexedSingleConstructor:" if engine == "reflekt" else "KClass.getConstructors:"
    member = {"reflekt": ".indexedSingleMember:", "reflektLite": ".liteSingleMember:"}.get(engine, "KClass.getMembers:")
    jmh = body("public static void invoke_avgt_jmhStub(")
    mx = list(instructions(body("private static void lambda$main$0(perf.BodyCalls);")).values())
    if (lookup.count(ctor) != 2 or lookup.count(member) != 2
            or ("LiteKt.liteClass:" in code) != (engine == "reflektLite")
            or ("getLiteKClass:" in code) != (engine == "lite")
            or code.count(".indexedCallable:") != (4 if engine == "reflekt" else 0)
            or "perf/BodyLookupKt.resolved:" not in body("private void prepare(int)")
            or "getCheckedBody" not in body("private static java.lang.String checkedBody(")
            or "perf/jmh_generated/BodyCalls_jmhType.setup:()V" not in code
            or jmh.count("BodyCalls_jmhType.invoke:()Ljava/lang/Object;") != 1
            or "perf/AllocationProbe.run:" not in body("public static void main(")
            or mx != ["aload_0", "invokevirtual invoke:()Ljava/lang/Object;", "putstatic result:Ljava/lang/Object;", "return"]):
        raise ValueError(f"Unexpected {key} {engine} body lookup or probe")


def verify_archive(folder, key, engine, cases):
    verify_route((folder / f"{engine}.bodies.txt").read_text(), key, engine)
    return validate_setup((folder / f"{engine}.setup.txt").read_text(), key, engine, cases)


def receipts(folder, engine):
    return {name: fingerprint(folder / f"{engine}.{name}.txt") for name in ("bodies", "setup")}


def check(cp, key, engine, cases, folder):
    classes = ["perf.BodyCalls", "perf.BodyRoute", "perf.BodyLookupKt", "perf.ApiKt",
               "perf.jmh_generated.BodyCalls_invoke_jmhTest"]
    bytecode = subprocess.check_output(["javap", "-c", "-p", "-classpath", cp, *classes], text=True)
    (folder / f"{engine}.bodies.txt").write_text(bytecode)
    out = subprocess.check_output([*JAVA, "-cp", cp, "perf.BodyCalls", "--check", *cases], text=True, timeout=180)
    (folder / f"{engine}.setup.txt").write_text(out)
    verify_archive(folder, key, engine, cases)
