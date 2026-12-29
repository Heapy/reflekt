"""Local publication verification shared by the independent consumer and archive checks."""
from pathlib import Path
import re
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[2]
GROUP = "io.heapy.reflekt"
VERSION = re.search(r"^version=(.+)$", (ROOT / "gradle.properties").read_text(), re.M)[1]
KOTLIN = ("2.4.21", "2.5.0")
LITE = "1.2.0-RC"
LIBRARIES = ("core", "runtime", "dsl", "lite", "fallback")


def require(ok, message):
    if not ok:
        raise AssertionError(message)


def daemon_profile(scratch: Path):
    # Gradle includes java.io.tmpdir in daemon compatibility. Reuse one process per history.
    scratch.mkdir(parents=True)
    return ('-Xmx512m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8 '
            f'"-Djava.io.tmpdir={scratch.resolve().as_posix()}"')


def incremental_settings(project: Path, profile: str):
    (project / "gradle.properties").write_text(
        f"org.gradle.jvmargs={profile}\n"
        "org.gradle.daemon.idletimeout=60000\n"
        "kotlin.build.report.output=file\nkotlin.build.report.verbose=true\n")


def gradle(project, log, *tasks, failure=None, wrapper=None):
    command = [str(wrapper or ROOT / "gradlew"), "-p", str(project), "--no-build-cache", "--no-configuration-cache",
               "--console=plain", "--warning-mode=fail", "-Pkotlin.compiler.execution.strategy=in-process",
               "-Pkotlin.daemon.useFallbackStrategy=false", *tasks]
    with log.open("wb") as stream:
        result = subprocess.run(command, cwd=project, stdout=stream, stderr=subprocess.STDOUT)
    output = log.read_text()
    require(bool(result.returncode) == bool(failure) and (not failure or failure in output),
            f"Unexpected Gradle outcome in {log}\n{output[-2500:]}")
    if not failure and (error := re.search(r"^e: .*", output, re.M)):
        raise AssertionError(f"Unexpected compiler error in {log}\n{error.group()}")
    for resource in ("Metaspace", "heap space"):
        require(f"running out of JVM {resource}" not in output, f"Gradle reported {resource} pressure in {log}")
    require(" FROM-CACHE" not in output, f"Unexpected cache restoration in {log}")
    return output


def checkout(target):
    """Use only the inputs of the publish and site tasks, excluding local build trees."""
    target.mkdir()
    for name in ("gradlew", "gradlew.bat", "gradle.properties", "build.gradle.kts", "settings.gradle.kts", "LICENSE", "README.md"):
        shutil.copy2(ROOT / name, target / name)
    for name in (*LIBRARIES, "compiler", "gradle-plugin", "gradle", "shared", "portable", "docs"):
        shutil.copytree(ROOT / name, target / name, ignore=shutil.ignore_patterns(
            ".gradle", ".kotlin", "build", "node_modules", ".DS_Store", "__pycache__"))
    return target
