"""Run one frozen Ktor host against four isolated Kotlin handler distributions."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "integration/ktor"
ENGINES = ("full", "lite", "generated", "generatedLite")
SCENARIOS = ("omitted", "explicit", "upper", "null", "before", "over", "after", "missing",
             "fraction", "unknown", "syntax", "media", "missing-route")


def tool(name):
    return Path(os.environ["JAVA_HOME"]) / "bin" / name if os.environ.get("JAVA_HOME") else name


def prepare(project):
    shutil.copytree(FIXTURE, project, dirs_exist_ok=True)
    shutil.copyfile(ROOT / "integration/gradle.properties", project / "gradle.properties")
    for name in ENGINES:
        (project / name).mkdir()


def compile_project(project, version, out):
    release, = [line.split("=", 1)[1] for line in (ROOT / "gradle.properties").read_text().splitlines()
                if line.startswith("version=")]
    command = [ROOT / "gradlew", "-p", project, "--console=plain", "--no-build-cache",
               f"-Pcompiler={version}", f"-PreflektVersion={release}"]
    legacy = project / "legacy/build/libs/legacy.jar"
    copied = project / "build/apps/server/legacy.jar"
    log = out / "compilation.log"
    with log.open("w") as stream:
        for task in (":legacy:jar", ":bundle"):
            result = subprocess.run([*command, task], stdout=stream, stderr=subprocess.STDOUT, cwd=ROOT)
            if result.returncode:
                raise RuntimeError(log.read_text()[-8192:])
            if task == ":legacy:jar":
                frozen = legacy.read_bytes()
    if frozen != legacy.read_bytes() or frozen != copied.read_bytes():
        raise ValueError("The host changed the precompiled library")
    return hashlib.sha256(frozen).hexdigest()


def classpaths(apps, version, out):
    result = {}
    for name in ("server", *ENGINES):
        folder = apps / name
        jars = sorted(p.name for p in folder.glob("*.jar"))
        result[name] = jars
        full = name in ("server", "full")
        lite = name in ("lite", "generatedLite")
        generated = name.startswith("generated")
        required = {"kotlin-reflect-": full, "kotlinx.reflect.lite-": lite, "reflekt-runtime-": generated,
                    "reflekt-core-": generated, "reflekt-lite-": generated and lite,
                    "reflekt-fallback-": False, "kotlin-compiler-": False, "bridge.jar": False,
                    "ktor-server-core-jvm-": name == "server", "ktor-server-test-host-jvm-": name == "server",
                    "kotlinx-serialization-json-jvm-": True}
        for prefix, expected in required.items():
            found = [jar for jar in jars if jar.startswith(prefix)]
            if len(found) != int(expected):
                raise ValueError(f"{name}: expected {int(expected)} {prefix} JARs, got {found}")
        if full and f"kotlin-reflect-{version}.jar" not in jars:
            raise ValueError(f"Mismatched Full on {name}")
        with ZipFile(folder / f"{name}.jar") as jar:
            models = ("web/Command", "web/Problem") if name == "server" else ("handlers/Reply",)
            serializers = {f"{dto}$$serializer.class" for dto in models}
            if serializers - set(jar.namelist()):
                raise ValueError(f"Missing generated JSON serializers: {serializers - set(jar.namelist())}")
            indexed = any(path.startswith("handlers/ReflektIndex_") for path in jar.namelist())
            if indexed != generated:
                raise ValueError(f"{name} indexed={indexed}")
        if name != "server":
            dump = subprocess.check_output([tool("javap"), "-classpath", folder / f"{name}.jar", "-c", "-p",
                                            "handlers.ApiKt", "handlers.Plugin"], text=True)
            (out / f"{name}.javap").write_text(dump)
            if ("io/heapy/reflekt/" in dump) != generated:
                raise ValueError(f"Wrong reflection engine in {name}")
    return result


def frozen_probe(server, out):
    legacy = server / "legacy.jar"
    dump = subprocess.check_output([tool("javap"), "-classpath", legacy, "-c", "-p", "frozen.FrozenKt"], text=True)
    (out / "frozen.javap").write_text(dump)
    if "io/heapy/reflekt" in dump or not all(call in dump for call in (
            "kotlin/reflect/KClass.getMembers:", "kotlin/reflect/KCallable.call:")):
        raise ValueError("Expected untransformed Kotlin reflection in the dependency")
    stdlib, = [jar for jar in server.glob("kotlin-stdlib-*.jar") if jar.name[len("kotlin-stdlib-")].isdigit()]
    cp = os.pathsep.join(map(str, (legacy, stdlib)))
    result = subprocess.run([tool("java"), "-Xverify:all", "-cp", cp, "frozen.FrozenKt"],
                            text=True, capture_output=True)
    (out / "without-full.log").write_text(result.stdout + result.stderr)
    if not result.returncode or "KotlinReflectionNotSupportedError" not in result.stderr:
        raise ValueError("An unmodified Full call unexpectedly worked without kotlin-reflect")


def launch(project, engine, mode, out, *, mutant=False):
    bridge = project / "bridge/build/libs/bridge.jar"
    main = "fixture.bridge.Launcher"
    args = (["--module-path", bridge, "-m", "fixture.bridge/" + main] if mode == "jpms"
            else ["-cp", bridge, main])
    log = out / f"{mode}-{engine}{'-mutated' if mutant else ''}.log"
    result = subprocess.run([tool("java"), "-Xverify:all", *args, project / "build/apps", engine, mode],
                            text=True, capture_output=True, timeout=90)
    log.write_text(result.stdout + result.stderr)
    if mutant:
        reason = "KotlinReflectionNotSupportedError" if engine == "generated" else "kotlinx.reflect.lite.impl.KFunctionImpl"
        if not result.returncode or "omitted returned 500" not in result.stderr or reason not in result.stderr:
            raise ValueError(f"Expected uninstrumented {engine} to fail on its first request with {reason}. See {log}")
        return
    if result.returncode:
        raise RuntimeError(f"{mode}/{engine} failed\n" + log.read_text()[-6144:])
    rows = [line for line in result.stdout.splitlines() if line.startswith("HTTP\t")]
    if tuple(line.split("\t")[1] for line in rows) != SCENARIOS:
        raise ValueError(f"Incomplete HTTP scenarios in {log}")
    return rows


def replace_adapter(apps, reference, generated):
    # Keep every generated index and handler class. Replace only the API adapter with its uninstrumented twin.
    original = apps / generated / f"{generated}.jar"
    changed = apps / "changed.jar"
    target = "handlers/ApiKt.class"
    with ZipFile(apps / reference / f"{reference}.jar") as native, ZipFile(original) as before, ZipFile(changed, "w") as after:
        if before.read(target) == native.read(target):
            raise ValueError(f"{generated} has no instrumented adapter")
        for entry in before.infolist():
            after.writestr(entry, native.read(target) if entry.filename == target else before.read(entry))
    changed.replace(original)


def verify(version, mutate):
    out = ROOT / "build" / f"ktor-{version}"
    out.mkdir(parents=True, exist_ok=True)
    summary_file = out / "summary.json"
    summary_file.unlink(missing_ok=True)
    with tempfile.TemporaryDirectory(prefix="ktor-app-", dir=ROOT / "build") as directory:
        project = Path(directory)
        prepare(project)
        frozen = compile_project(project, version, out)
        apps = project / "build/apps"
        paths = classpaths(apps, version, out)
        frozen_probe(apps / "server", out)
        baseline = None
        for mode in ("classpath", "jpms"):
            for name in ENGINES:
                responses = launch(project, name, mode, out)
                if baseline is None:
                    baseline = responses
                if responses != baseline:
                    raise ValueError(f"{mode}/{name} differs from Full\n{baseline}\n{responses}")
                print(f"Kotlin {version} {mode}/{name} matched {len(responses)} responses", flush=True)
        if mutate:
            for reference, generated in (("full", "generated"), ("lite", "generatedLite")):
                replace_adapter(apps, reference, generated)
                for mode in ("classpath", "jpms"):
                    launch(project, generated, mode, out, mutant=True)
                    print(f"Kotlin {version} {mode}/{generated} caught uninstrumented adapter")
        summary = {"kotlin": version, "legacySha256": frozen, "classpaths": paths,
                   "responses": baseline, "checkedMutations": mutate}
        summary_file.write_text(json.dumps(summary, indent=2, sort_keys=True) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=("2.4.21", "2.5.0"), default="2.5.0")
    parser.add_argument("--mutate", action="store_true", help="Swap each instrumented API for native bytecode")
    args = parser.parse_args()
    verify(args.kotlin, args.mutate)
