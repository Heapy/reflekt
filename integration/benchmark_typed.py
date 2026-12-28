"""Measure Kotlin Function2.invoke on indexed method handles, with a Full control."""
import os
import re
import shutil
import subprocess
from statistics import mean
from zipfile import ZipFile

from allocation_samples import BATCHES, parse_batches
from benchmark import JAVA
from benchmark_inputs import CLASSPATH_PROTOCOL

SUITE = "typed-invoke"
BASELINE = "9f57697794e18bc5a57f00eeccd69d087e88ba3a"  # e92c25f7^
ENGINES = ("full", "reflekt")
CASES = {f"invoke-{n}": dict(count=n, threads=1) for n in (1, 32)}
MAIN = "perf.TypedInvoke"


def install(projects, info):
    if info["before"]["revision"] != BASELINE:
        raise ValueError(f"{SUITE} requires the pre-dispatch baseline {BASELINE}")
    source = projects["after"] / "api-benchmarks/src/typed"
    # Distinct methods force a mixed dispatch site. All arguments and results fit the Integer cache.
    declarations = ["package perf", ""]
    routes = ["internal fun receiver(index: Int): Any = when (index) {", "    0 -> Sample(0)"]
    for i in range(1, 32):
        declarations.append(f"class TypedSample{i}(val number: Int) {{ fun plus(delta: Int = 7) = number + delta }}")
        routes.append(f"    {i} -> TypedSample{i}({i})")
    code = "\n".join([*declarations, "", *routes, '    else -> error("Invalid receiver")', "}", ""])
    for project in projects.values():
        target = project / "api-benchmarks/src/main"
        if any((target / f.relative_to(source)).exists() for f in source.rglob("*") if f.is_file()):
            raise ValueError("Refusing to overwrite an existing typed workload")
        shutil.copytree(source, target, dirs_exist_ok=True)
        with (target / "kotlin/perf/TypedReceivers.kt").open("x") as generated:
            generated.write(code)


def owner(key, engine):
    if engine == "full":
        return "kotlin.reflect.jvm.internal.KotlinKNamedFunction"
    return "io.heapy.reflekt.invocation." + {"before": "FunctionTwo", "after": "SharedFunction"}[key]


def verify_bytecode(text, key, engine):
    def body(signature):
        return text.partition(signature)[2].partition("\n\n")[0]

    setup = body("public perf.TypedRoute(T);")
    route = body("public final int invoke();")
    driver = body("public int invoke();")
    probe = body("private void probe();")
    jmh = body("public static void invoke_avgt_jmhStub(")
    target = "kotlin/jvm/functions/Function2.invoke:"
    if ((setup.count("indexedSingleMember:"), setup.count("KClass.getMembers:")) != (
            (1, 0) if engine == "reflekt" else (0, 1))
            or "beforeCheckcastToFunctionOfArity:" not in setup
            or route.count(target) != 1 or "iconst_1" not in route
            or any(token in route + driver for token in ("indexed", ".getMembers:", ".call:", ".plus:", "anewarray"))
            or driver.count("perf/TypedRoute.invoke:()I") != 1 or "iand" not in driver or "aaload" not in driver
            or jmh.count("TypedInvoke_jmhType.invoke:()I") != 1 or "TypedInvoke_jmhType.setup:()V" not in text
            or probe.count("Method invoke:()I") != 1 or "perf/AllocationProbe.result:I" not in probe
            or "perf/AllocationProbe.run:" not in text):
        raise ValueError(f"Unexpected {key} {engine} typed invocation path")
    if engine == "reflekt":
        implementation = body("public java.lang.Object invoke(java.lang.Object, java.lang.Object);")
        if (f"class {owner(key, engine)} " not in text or not implementation
                or key == "before" and target not in implementation):
            raise ValueError(f"Unexpected {key} indexed handle")


def verify_setup(folder, key, engine):
    verify_bytecode((folder / f"{engine}.typed.txt").read_text(), key, engine)
    for name, case in CASES.items():
        observed = (folder / f"{engine}-{name}.setup.txt").read_text().splitlines()
        if observed != [f"{case['count']} {owner(key, engine)}"]:
            raise ValueError(f"Unexpected {key} {engine} {name} handle or dispatch")


def verify_pair_dispatch(bytecode):
    # Old captures remain replayable. New runs must reach the installed typed body before any
    # fallback array or failure snapshot, even when the class mix prevents scalar replacement.
    method = bytecode.partition("public java.lang.Object invoke(java.lang.Object, java.lang.Object);")[2]
    method = method.partition("\n\n")[0]
    direct, found, _ = method.partition("io/heapy/reflekt/invocation/PairInvoker.invokePair:")
    if (direct.count("getfield") != 1 or "Field pair:Lio/heapy/reflekt/invocation/PairInvoker;" not in direct
            or "instanceof" in direct or "checkcast" in direct):
        raise ValueError("Classify the pair invoker at linkage, outside the mixed Function2 path")
    if not found or any(op in direct for op in ("anewarray", "aastore", "typed:", "dispatch:")):
        raise ValueError("Shared Function2 must call the linked pair invoker without an argument array")


def verify_pair_bodies(bytecode):
    expected = {"Sample", *(f"TypedSample{i}" for i in range(1, 32))}
    found = []
    for body in bytecode.split("\n\n"):
        target = re.search(r"Method perf/(\w+)\.plus:\(I\)I", body)
        if not target:
            continue
        if ("(java.lang.Object, java.lang.Object);" not in body
                or any(op in body for op in ("anewarray", "aaload", "aastore"))):
            raise ValueError(f"Unexpected array adapter for {target[1]}")
        found.append(target[1])
    links = bytecode.count(":invokePair:()Lio/heapy/reflekt/invocation/PairInvoker;")
    if links != len(expected) or sorted(found) != sorted(expected):
        raise ValueError("Missing or repeated scalar body for a typed receiver")


def check(classpath, folder, key, engine):
    classes = ["perf.TypedRoute", MAIN, "perf.jmh_generated.TypedInvoke_invoke_jmhTest"]
    if engine == "reflekt":
        classes.append(owner(key, engine))
    if key == "after" and engine == "reflekt":
        with ZipFile(classpath.partition(os.pathsep)[0]) as jar:
            classes.extend(name[:-6].replace("/", ".") for name in jar.namelist()
                           if re.fullmatch(r"perf/ReflektIndex_[^$/]+\.class", name))
    bytecode = subprocess.check_output(["javap", "-c", "-p", "-classpath", classpath, *classes], text=True)
    (folder / f"{engine}.typed.txt").write_text(bytecode)
    for name, case in CASES.items():
        raw = subprocess.check_output([*JAVA, "-cp", classpath, MAIN, str(case["count"])], text=True, timeout=60)
        (folder / f"{engine}-{name}.setup.txt").write_text(raw)
    verify_setup(folder, key, engine)
    if key == "after" and engine == "reflekt":
        verify_pair_dispatch(bytecode)
        verify_pair_bodies(bytecode)


def settings(profile):
    return dict(jvmArgs=JAVA[1:], batches=list(BATCHES[profile]))


def allocation(text, key, engine, name, profile):
    receivers, handle, raw = text.split(maxsplit=2)
    operations, _, batches = BATCHES[profile]
    sample = parse_batches(raw, batches)
    if (receivers != str(CASES[name]["count"]) or handle != owner(key, engine)
            or sample["operations"] != operations):
        raise ValueError(f"Unexpected caller allocation trial for {key} {engine} {name}")
    return mean(sample["bytes"]) / operations


def measure_mx(classpath, folder, i, key, engine, name, profile):
    args = [str(CASES[name]["count"]), *map(str, BATCHES[profile])]
    raw = subprocess.check_output([*JAVA, "-cp", classpath, MAIN, *args], timeout=180, text=True)
    (folder / "forks" / str(i) / f"{engine}-{name}.mx").write_text(raw)
    allocation(raw, key, engine, name, profile)


def read_mx(folder, key, data, profile, forks):
    if (key == "before" and data["revision"] != BASELINE
            or data.get("dirty") is not False or data["workload"].get("origin") != "fixture"
            or type(data.get("classpathProtocol")) is not int or data["classpathProtocol"] != CLASSPATH_PROTOCOL
            or data.get("caller") != settings(profile)
            or set(data["workload"].get("bytecode", {})) != set(ENGINES)
            or any(not re.fullmatch("[0-9a-f]{64}", digest) for digest in data["workload"]["bytecode"].values())):
        raise ValueError("Unexpected typed invocation inputs")
    if (any(set(data[field]) != set(ENGINES) for field in ("artifacts", "warm", "cold"))
            or any(set(cases) != set(CASES) for cases in data["warm"].values())
            or set(folder.glob("jmh-*.json")) != {folder / f"jmh-{engine}.json" for engine in ENGINES}):
        raise ValueError("Unexpected typed invocation inventory")
    raw = folder / "forks"
    expected = {raw / str(i) / f"{engine}-{name}.{ext}" for i in range(forks)
                for engine in ENGINES for name in CASES for ext in ("json", "mx")}
    if {f for f in raw.rglob("*") if f.is_file()} != expected:
        raise ValueError("Missing or unexpected typed invocation trials")
    samples = {}
    for engine in ENGINES:
        verify_setup(folder, key, engine)
        for name in CASES:
            samples[engine, name] = [
                allocation((raw / str(i) / f"{engine}-{name}.mx").read_text(), key, engine, name, profile)
                for i in range(forks)]
    return samples
