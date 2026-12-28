"""Verify unindexed lookups separately from the indexed ApiCalls workload."""
import os
from pathlib import Path
import shutil
import subprocess

from benchmark import JAVA
from benchmark_workload import require_same

MISS_TARGETS = ("jdk", "kotlin", "platform")


def install_misses(project, source=Path(__file__).parent / "api-benchmarks/src/misses"):
    # Older revisions have no misses source set. Keep their build scripts and API aliases intact.
    target = project / "api-benchmarks/src/main"
    if any((target / path.relative_to(source)).exists() for path in source.rglob("*") if path.is_file()):
        raise ValueError("Refusing to overwrite an existing misses workload")
    shutil.copytree(source, target, dirs_exist_ok=True)


def verify_miss_controls(classpaths):
    # Isolate changes to ClassCache. Include the compiled workload, adapters and fallback provider.
    require_same({side: [jar for jar in entries if not jar["name"].startswith("reflekt-core-")]
                  for side, entries in classpaths.items()})


def without_fallback(classpath, *, legacy=False):
    paths = classpath.split(os.pathsep)
    if legacy:
        # The monolith contains the fallback itself. Remove only Full and check its actual call stack.
        names = [Path(p).name for p in paths]
        if (sum(n.startswith("runtime-") for n in names) != 1
                or sum(n.startswith("kotlin-reflect-") for n in names) != 1
                or any(n.startswith("reflekt-") for n in names)):
            raise ValueError("Expected the original runtime alongside kotlin-reflect")
        return os.pathsep.join(p for p in paths if not Path(p).name.startswith("kotlin-reflect-"))
    remaining = [path for path in paths if not Path(path).name.startswith("reflekt-fallback-")]
    if len(remaining) != len(paths) - 1 or not any(Path(p).name.startswith("kotlin-reflect-") for p in remaining):
        raise ValueError("Expected one Reflekt fallback provider alongside kotlin-reflect")
    return os.pathsep.join(remaining)


def fallback_failed(result, target, legacy):
    """The removed component must fail on the measured call path, in the expected order."""
    lines = [line for line in result.stderr.splitlines() if not line.startswith("Picked up JAVA_TOOL_OPTIONS:")]
    if result.returncode != 1 or not lines:
        return False
    tail = ("perf.MissesKt.constructorCount", f"perf.ClassMisses.{target}", "perf.ClassMisses.main")
    if legacy:
        error = "kotlin.jvm.KotlinReflectionNotSupportedError:"
        paths = [("kotlin.jvm.internal.ClassReference.error", "kotlin.jvm.internal.ClassReference.getConstructors",
                  "io.heapy.reflekt.ClassOperationsKt.platformClassValue",
                  "io.heapy.reflekt.ClassOperationsKt.indexedClassValue", *tail)]
    else:
        error = "java.lang.UnsupportedOperationException: No Reflekt metadata for this operation."
        index = "io.heapy.reflekt.index.IndexKt."
        paths = [(index + method, index + "fallback", "io.heapy.reflekt.runtime.ClassOperationsKt.indexedClassValue", *tail)
                 for method in ("getFallback", "missingFallback")]
    frames = tuple(line.strip().partition("(")[0] for line in lines[1:])
    return (lines[0].startswith(f'Exception in thread "main" {error}') and
            any(frames == tuple("at " + method for method in path) for path in paths))


def verify_misses(classpath, engine, folder, *, legacy=False):
    code = subprocess.check_output(
        ["javap", "-c", "-p", "-classpath", classpath, "perf.ClassMisses", "perf.ApiKt", "perf.MissesKt"],
        text=True)
    (folder / f"{engine}.misses.bytecode.txt").write_text(code)
    calls = code.partition("class perf.MissesKt")[2]
    bridge = code.partition("class perf.ApiKt")[2].partition("class perf.MissesKt")[0]
    markers = {
        "full": ("kotlin/reflect/KClass.getConstructors:",),
        "reflektFull": ("ClassOperation.CONSTRUCTORS:", "ClassOperationsKt.indexedClassValue:"),
        "lite": ("kotlinx/reflect/lite/KClass.getConstructors:",),
        "reflektLite": ("kotlinx/reflect/lite/KClass.getConstructors:",),
    }
    if legacy:
        markers["reflektFull"] = ("String constructors", "io/heapy/reflekt/ClassOperationsKt.indexedClassValue:"
                                  "(Lkotlin/reflect/KClass;Ljava/lang/String;)")
    if (code.count("perf/MissesKt.constructorCount:") != len(MISS_TARGETS)
            or "perf/ApiKt.mirror:" not in calls
            or (engine == "lite" and "getLiteKClass:" not in bridge)
            or (engine == "reflektLite" and "LiteKt.liteClass:" not in bridge)
            or not all(token in calls for token in markers[engine])):
        raise ValueError(f"Unexpected miss call sites for {engine}")

    implementation = "kotlinx.reflect.lite." if engine in ("lite", "reflektLite") else "kotlin.reflect.jvm."
    for target in MISS_TARGETS:
        command = ["perf.ClassMisses", engine, target]
        if legacy:
            command.append("b3")
        result = subprocess.check_output([*JAVA, "-cp", classpath, *command], text=True)
        (folder / f"{engine}-{target}.mirror.txt").write_text(result)
        if not result.startswith(implementation):
            raise ValueError(f"Unexpected {engine} mirror for {target}: {result}")
        if engine == "reflektFull":
            failed = subprocess.run([*JAVA, "-cp", without_fallback(classpath, legacy=legacy), *command],
                                    text=True, capture_output=True)
            removed = "full" if legacy else "provider"
            (folder / f"{engine}-{target}.without-{removed}.txt").write_text(failed.stderr)
            if not fallback_failed(failed, target, legacy):
                raise ValueError(f"Missing proof of Full fallback for {target}: {failed.stderr}")
