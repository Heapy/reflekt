"""Untimed checks for the Java array boundary, selected handles and the pre-split numeric conversion."""
import re
import subprocess

from benchmark import JAVA

TYPES = {"bounded": "java.lang.StringBuilder", "nullable": "java.lang.Integer", "nullBound": "null",
         "widen": "java.lang.Short", "exactLong": "java.lang.Long", "vararg": "java.lang.CharSequence[]"}


def handle(key, engine):
    return {"full": "kotlin.reflect.jvm.internal.KotlinKNamedFunction",
            "lite": "kotlinx.reflect.lite.impl.KFunctionImpl",
            "reflekt": "io.heapy.reflekt." + ("" if key == "before" else "invocation.") + "GeneratedFunction",
            "reflektLite": "io.heapy.reflekt." + ("" if key == "before" else "lite.") + "FunctionAdapter"}[engine]


def unsupported(key, engine, case):
    # The original index casts boxed inputs to Long. Never time a failed call or substitute a Long.
    return key == "before" and engine in ("reflekt", "reflektLite") and case in ("widen", "widenMore")


def verify_failure(status, error, engine):
    if status != 1:
        raise ValueError(f"Unexpected exit code {status} in {engine}")
    verify_failure_trace(error, engine)


def verify_failure_trace(error, engine):
    adapter = r"\s+at io\.heapy\.reflekt\.CallableAdapter\.call\(Lite\.kt:\d+\)" if engine == "reflektLite" else ""
    trace = (r'^Exception in thread "main" java\.lang\.ClassCastException: class java\.lang\.Short '
             r'cannot be cast to class java\.lang\.Long\b[^\n]*'
             r'\s+at perf\.ReflektIndex_[a-f0-9]+\.register\S*\(BorrowedTarget\.kt(?::\d+)?\)'
             r'\s+at io\.heapy\.reflekt\.GeneratedFunction\.call\(Details\.kt:\d+\)' + adapter +
             r'\s+at perf\.Borrowed\.invoke\(Borrowed\.java:\d+\)')
    if not re.search(trace, error, re.MULTILINE):
        raise ValueError(f"Unverified original Short to Long failure in {engine}: {error}")


def validate_setup(stdout, key, engine, cases):
    expected = []
    for case in cases:
        if case.startswith("arity"):
            slots = ["java.lang.Integer"] * int(case[5:])
        else:
            slots = ["java.lang.Integer"] * (2 if case.endswith("More") else 0)
            slots.append(TYPES[case.removesuffix("More")])
        # Verify the actual JMH setup and the alternate input, in that order.
        expected.extend([" ".join([case, handle(key, engine), "perf.BorrowedTarget", *slots])] * 2)
    if stdout.splitlines() != expected:
        raise ValueError(f"Unexpected {key} {engine} handles or Java arguments: {stdout}")


def verify_setup(cp, key, engine, cases, folder):
    def check(names, target):
        result = subprocess.run([*JAVA, "-cp", cp, "perf.Borrowed", "--check", *names],
                                text=True, capture_output=True, timeout=180)
        (folder / f"{engine}.{target}.txt").write_text(result.stdout + result.stderr)
        return result

    supported = []
    for case in cases:
        if unsupported(key, engine, case):
            result = check([case], case)
            if result.stdout:
                raise ValueError(f"Original {engine} unexpectedly accepted the timed {case} input")
            verify_failure(result.returncode, result.stderr, engine)
        else:
            supported.append(case)
    if supported:
        result = check(supported, "setup")
        result.check_returncode()
        validate_setup(result.stdout, key, engine, supported)


def verify_call(code, engine):
    api = "kotlinx/reflect/lite" if engine in ("lite", "reflektLite") else "kotlin/reflect"
    body = code.partition("public int invoke();")[2].partition("\n\n")[0]
    ops = re.findall(r"^\s*\d+:\s+(\w+)", body, re.MULTILINE)
    # A spread, adapter, per-call lookup or copied array can return the same answer.
    expected = ["aload_0", "getfield", "aload_0", "getfield", "invokeinterface", "checkcast", "invokevirtual", "ireturn"]
    if (ops != expected or f"Field method:L{api}/KCallable;" not in body
            or "Field arguments:[Ljava/lang/Object;" not in body
            or f"InterfaceMethod {api}/KCallable.call:([Ljava/lang/Object;)Ljava/lang/Object;" not in body
            or "java/lang/Integer.intValue:()I" not in body):
        raise ValueError(f"{engine} must pass the stored Java array to KCallable.call exactly once")


def verify_route(cp, engine, folder):
    code = subprocess.check_output(["javap", "-c", "-p", "-classpath", cp, "perf.Borrowed", "perf.BorrowedLookupKt",
                                    "perf.BorrowedTarget", "perf.ApiKt", "perf.jmh_generated.Borrowed_invoke_jmhTest"],
                                   text=True)
    (folder / f"{engine}.borrowed.txt").write_text(code)
    verify_route_code(code, engine)


def verify_route_code(code, engine):
    verify_call(code, engine)
    setup = code.partition("class perf.BorrowedLookupKt {")[2].partition("\n}")[0]
    if engine == "reflekt":
        if ".indexedClassValue:" not in setup or ".indexedCallable:" not in setup:
            raise ValueError("The Java caller needs a resolved declaration in the absence of Full")
    elif "KClass.getMembers:" not in setup or ("LiteKt.liteClass:" in code) != (engine == "reflektLite"):
        raise ValueError(f"Unexpected setup route for {engine}")
    trial = code.partition("public static void invoke_avgt_jmhStub(")[2].partition("\n\n")[0]
    init = code.partition("Borrowed_jmhType _jmh_tryInit_")[2].partition("\n\n")[0]
    allocation = code.partition("void lambda$main$0(perf.Borrowed);")[2].partition("\n}")[0]
    if ("Borrowed_jmhType.setup:" not in init or trial.count("Borrowed_jmhType.invoke:") != 1
            or "perf/AllocationProbe.run:" not in code or "Method invoke:()I" not in allocation
            or "perf/AllocationProbe.result:I" not in allocation):
        raise ValueError(f"The JMH and allocation probes must both call Borrowed.invoke in {engine}")
    for suffix, prefix in (("", ""), ("More", "int, int, ")):
        for signature in (f"<T extends java.lang.CharSequence> int bounded{suffix}({prefix}T);",
                          f"<T extends java.lang.Integer> int nullable{suffix}({prefix}T);",
                          f"<T extends java.lang.CharSequence> int vararg{suffix}({prefix}T...);",
                          f"int widen{suffix}({prefix}long);"):
            if signature not in code:
                raise ValueError(f"Missing JVM declaration {signature}")
