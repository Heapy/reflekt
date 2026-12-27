"""Verify unindexed lookups separately from the indexed ApiCalls workload."""
import os
from pathlib import Path
import shutil
import subprocess

from benchmark import JAVA
from benchmark_workload import require_same

MISS_TARGETS = ("jdk", "kotlin")


def install_misses(project):
    # Older revisions have no misses source set. Keep their build scripts and API aliases intact.
    source = Path(__file__).parent / "api-benchmarks/src/misses"
    shutil.copytree(source, project / "api-benchmarks/src/main", dirs_exist_ok=True)


def verify_miss_controls(classpaths):
    # Isolate changes to ClassCache. Include the compiled workload, adapters and fallback provider.
    require_same({side: [jar for jar in entries if not jar["name"].startswith("reflekt-core-")]
                  for side, entries in classpaths.items()})


def without_fallback(classpath):
    paths = classpath.split(os.pathsep)
    remaining = [path for path in paths if not Path(path).name.startswith("reflekt-fallback-")]
    if len(remaining) != len(paths) - 1 or not any(Path(p).name.startswith("kotlin-reflect-") for p in remaining):
        raise ValueError("Expected one Reflekt fallback provider alongside kotlin-reflect")
    return os.pathsep.join(remaining)


def verify_misses(classpath, engine, folder):
    code = subprocess.check_output(
        ["javap", "-c", "-p", "-classpath", classpath, "perf.ClassMisses", "perf.ApiKt", "perf.MissesKt"],
        text=True)
    (folder / f"{engine}.misses.bytecode.txt").write_text(code)
    markers = {
        "full": ("kotlin/reflect/KClass.getConstructors:",),
        "reflektFull": ("ClassOperation.CONSTRUCTORS:", "ClassOperationsKt.indexedClassValue:"),
        "lite": ("getLiteKClass:", "kotlinx/reflect/lite/KClass.getConstructors:"),
        "reflektLite": ("LiteKt.liteClass:", "kotlinx/reflect/lite/KClass.getConstructors:"),
    }
    if (code.count("perf/MissesKt.constructorCount:") != len(MISS_TARGETS)
            or "perf/ApiKt.mirror:" not in code.partition("class perf.MissesKt")[2]
            or not all(token in code for token in markers[engine])):
        raise ValueError(f"Unexpected miss call sites for {engine}")

    implementation = "kotlinx.reflect.lite." if engine in ("lite", "reflektLite") else "kotlin.reflect.jvm."
    for target in MISS_TARGETS:
        command = ["perf.ClassMisses", engine, target]
        result = subprocess.check_output([*JAVA, "-cp", classpath, *command], text=True)
        (folder / f"{engine}-{target}.mirror.txt").write_text(result)
        if not result.startswith(implementation):
            raise ValueError(f"Unexpected {engine} mirror for {target}: {result}")
        if engine == "reflektFull":
            # Keep kotlin-reflect. A direct, untransformed call would still succeed.
            failed = subprocess.run([*JAVA, "-cp", without_fallback(classpath), *command],
                                    text=True, capture_output=True)
            (folder / f"{engine}-{target}.without-provider.txt").write_text(failed.stderr)
            expected = ("java.lang.UnsupportedOperationException: No Reflekt metadata", "IndexKt.getFallback(",
                        "ClassOperationsKt.indexedClassValue(", f"perf.ClassMisses.{target}(")
            if not failed.returncode or not all(frame in failed.stderr for frame in expected):
                raise ValueError(f"Missing proof of Full fallback for {target}: {failed.stderr}")
