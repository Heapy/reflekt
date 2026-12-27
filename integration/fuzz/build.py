"""Build the same Kotlin files twice and run each reflection engine in a fresh JVM."""
import os
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile

from optimization_matrix import variants

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
KOTLIN = ("2.4.21", "2.5.0")
LITE = "1.2.0-RC"


def prepare(project: Path, modes: list[str], *, reference=True):
    names = ["oracle", *modes] if reference else modes
    for name in names:
        (project / name).mkdir()
    settings = (HERE.parent / "settings.gradle.kts").read_text().split("rootProject.name", 1)[0]
    modules = ", ".join(f'"{name}"' for name in names)
    (project / "settings.gradle.kts").write_text(settings + f'rootProject.name = "reflekt-fuzz"\ninclude({modules})\n')
    shutil.copyfile(HERE / "build.gradle.kts", project / "build.gradle.kts")
    shutil.copyfile(HERE.parent / "gradle.properties", project / "gradle.properties")


class BuildError(Exception):
    """Generated code must compile. A failed trial cannot witness a semantic mismatch."""


def build(project: Path, version: str, modes: list[str], *, reference=True):
    names = ["oracle", *modes] if reference else modes
    tasks = [f":{module}:bundle" for module in names]
    command = [str(ROOT / "gradlew"), "-p", str(project), f"-Pcompiler={version}",
               "-PfuzzPasses=" + ",".join(variants()["enabled"]), "-Pkotlin.incremental=false", "--no-build-cache", "--console=plain", *tasks]
    result = subprocess.run(command, cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if result.returncode:
        raise BuildError(result.stdout)


def classpath(project: Path, version: str, module: str, surface: str) -> list[Path]:
    folder = project / module / "build/bundle"
    lite = surface == "lite"
    probe = module != "oracle"
    exclude = ("kotlin-reflect-",) if lite else ("kotlinx.reflect.lite-", "reflekt-lite-", "kotlin-metadata-", "protobuf-")
    bundle = sorted(folder.glob("*.jar"))
    files = [jar for jar in bundle if not jar.name.startswith(exclude)]
    names = [jar.name for jar in files]
    required = {f"{module}.jar", f"kotlin-stdlib-{version}.jar"}
    if lite:
        required.update({f"kotlinx.reflect.lite-{LITE}.jar", f"kotlin-metadata-jvm-{version}.jar"})
    elif not probe:
        required.add(f"kotlin-reflect-{version}.jar")
    invalid = ("kotlin-reflect-", "reflekt-fallback-") if probe else ("reflekt-",)
    if (any(jar.name.startswith(invalid) for jar in bundle) or not required.issubset(names)
            or any(n.startswith("reflekt-core-") for n in names) != probe
            or any(n.startswith("reflekt-runtime-") for n in names) != probe
            or any(n.startswith("reflekt-lite-") for n in names) != (probe and lite)):
        raise ValueError(f"Wrong {module} {surface} runtime classpath: {[jar.name for jar in bundle]}")
    return files


def verify_bytecode(project: Path, module: str):
    probe = module != "oracle"
    with ZipFile(project / module / "build/bundle" / f"{module}.jar") as jar:
        index = "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
        if (index in jar.namelist()) != probe:
            raise ValueError(f"Unexpected index in {module}")
        expected = {"p" + f.stem[4:] for f in (project / "fixture").glob("Full[0-9]*.kt")}
        packages = {n.split("/")[1] for n in jar.namelist() if n.startswith("generated/p") and n.endswith(".class")}
        if packages != expected:
            raise ValueError(f"{module} has missing or stale generated packages: {sorted(packages ^ expected)}")
        # A plain Lite call could return the oracle's answer even if the bridge stopped lowering.
        for file in (project / "fixture").glob("Lite?*.kt"):
            package = "generated/p" + file.stem[4:] if file.stem[4:].isdigit() else "harness"
            owner = package + "/" + file.stem + "Kt"
            code = b"".join(jar.read(n) for n in jar.namelist() if n.startswith(owner) and n.endswith(".class"))
            if not code or (b"getLiteKClass" in code) == probe:
                raise ValueError(f"{module} uses the wrong Lite engine for {file.name}")


def run(files: list[Path], surface: str) -> str:
    java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
    args = [java, "-Xverify:all", "-cp", os.pathsep.join(map(str, files)), f"harness.{surface.title()}Kt"]
    result = subprocess.run(args, cwd=ROOT, capture_output=True, text=True, timeout=120)
    if result.returncode:
        raise RuntimeError(f"{surface} failed ({result.returncode}):\n{result.stdout}\n{result.stderr}")
    return result.stdout
