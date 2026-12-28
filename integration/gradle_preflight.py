"""Warm Gradle dependencies without rerunning a consumer, test, or measured task."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time


ROOT = Path(__file__).resolve().parents[1]
CENTRAL = "https://repo.maven.apache.org/maven2/"
GOOGLE_CENTRAL = "https://maven-central.storage-download.googleapis.com/maven2/"
PORTAL = "https://plugins.gradle.org/m2/"


def throttled_classpath(problem):
    # Gradle reports an unresolved POM with its dependency chain, a JAR as a direct download.
    lines = problem.splitlines()
    if len(lines) < 6:
        return False
    if re.fullmatch(r"Could not determine the dependencies of task ':reflekt-compiler:k[0-9]+Jar'\.", lines[0]):
        return (lines[1] == "> Could not resolve all files for configuration ':reflekt-compiler:includedEntryPoint'."
                and throttled_jars(lines[2:]))
    compile_jar = (lines[0] == "A problem occurred configuring project ':lib'."
                   and lines[1] == "> Could not resolve all files for configuration ':lib:compileClasspath'.")
    if not compile_jar and lines[1] != "> Could not resolve all artifacts for configuration 'classpath'.":
        return False
    project = re.fullmatch(r"A problem occurred configuring ((?:root )?project '[^']+')\.", lines[0])
    if not project:
        return False
    indent = "      "
    if len(lines) == 9 and not compile_jar:
        module = re.fullmatch(r"   > Could not resolve ([\w.-]+):([\w.+-]+):([\w.+-]+)\.", lines[2])
        chain = re.escape(f"         buildscript of {project[1]}") + r"(?: > [\w.+-]+:[\w.+-]+:[\w.+-]+(?::[\w.+-]+)?)+"
        if (not module or lines[3] != "     Required by:" or not re.fullmatch(chain, lines[4])
                or lines[5] != "   " + lines[2]):
            return False
        group, name, version = module.groups()
        file = f"{name}-{version}.pom"
        indent += "   "
    else:
        return throttled_jars(lines[2:])
    return throttled_resource(lines[-3:], group, name, version, file, indent)


def throttled_jars(lines):
    return bool(lines) and len(lines) % 4 == 0 and all(
        throttled_jar(lines[i:i + 4]) for i in range(0, len(lines), 4))


def throttled_jar(lines):
    jar = re.fullmatch(r"   > Could not download ([\w.+-]+\.jar) \(([\w.-]+):([\w.+-]+):([\w.+-]+)\)", lines[0])
    if not jar:
        return False
    file, group, name, version = jar.groups()
    classifier = r"(?:-gradle[0-9]+)?" if group == "org.jetbrains.kotlin" else ""
    if not re.fullmatch(re.escape(f"{name}-{version}") + classifier + r"\.jar", file):
        return False
    return throttled_resource(lines[1:], group, name, version, file, "      ")


def throttled_resource(lines, group, name, version, file, indent):
    # Accept a Plugin Portal redirect only when it resolves the same resource on Maven Central.
    resource, request, status = lines
    if status != indent + "      > Received status code 429 from server: Too Many Requests":
        return False
    path = f"{group.replace('.', '/')}/{name}/{version}/{file}"
    for source, target in ((CENTRAL, CENTRAL), (PORTAL, CENTRAL), (GOOGLE_CENTRAL, GOOGLE_CENTRAL)):
        if resource == f"{indent}> Could not get resource '{source}{path}'.":
            return any(request == f"{indent}   > Could not {method} '{target}{path}'." for method in ("GET", "HEAD"))
    return False


def wrapper(project):
    return project / ("gradlew.bat" if os.name == "nt" else "gradlew")


def missing_marker(problem, compiler):
    lines = problem.splitlines()
    for target in ("jvm", "multiplatform"):
        plugin = f"org.jetbrains.kotlin.{target}"
        header = f"Plugin [id: '{plugin}', version: '{compiler}', apply: false] was not found in any of the following sources:"
        marker = f"- Plugin Repositories (could not resolve plugin artifact '{plugin}:{plugin}.gradle.plugin:{compiler}')"
        prefix = [marker, "  Searched in the following repositories:"]
        repositories = ["    MavenRepo", "    Gradle Central Plugin Repository"]
        mirrored = [f"    GoogleCentral({GOOGLE_CENTRAL})", *repositories]
        if lines and lines[0] == header and (lines[-4:] == prefix + repositories or lines[-5:] == prefix + mirrored):
            return True
    return False


def resolve_only(gradle, project, retryable, *, waits=(30, 90), compiler=None, devkit=False):
    command = [*gradle, "-p", str(project), "--console=plain", "--no-configuration-cache", "--no-configure-on-demand"]
    if compiler:
        command.append(f"-Pcompiler={compiler}")
    plan = ["--dry-run", ":reflekt-compiler:assemble"] if devkit else ["help"]
    for delay in (*waits, None):
        result = subprocess.run([*command, *plan], cwd=project, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        if result.returncode == 0:
            return
        output = result.stdout
        print(output, end="", flush=True)
        problem = re.findall(r"^\* What went wrong:\n(.*?)\n\n\* Try:", output, re.M | re.S)
        if (delay is None or len(problem) != 1 or output.count("FAILURE: Build failed with an exception.") != 1
                or re.search(r"^(> Task |e: |Execution failed for task )", output, re.M)
                or not retryable(problem[0])):
            result.check_returncode()
        print(f"Retrying Gradle dependency resolution in {delay}s.", flush=True)
        time.sleep(delay)
        if compiler and "--refresh-dependencies" not in command:
            command.append("--refresh-dependencies")


def kotlin_toolchain(work, compiler):
    fixtures = ROOT / "testkit/fixtures"
    project = work / "toolchain"
    shutil.copytree(fixtures / "toolchain", project, ignore=shutil.ignore_patterns(".gradle", "build"))
    shutil.copy2(fixtures / "gradle.properties", project)
    resolve_only([wrapper(ROOT)], project, lambda error: missing_marker(error, compiler) or throttled_classpath(error),
                 compiler=compiler)


def consumer_help(gradle, project, properties):
    def outputs():
        # KGP may log a failed build service even when Gradle exits successfully.
        patterns = (".gradle", ".kotlin", "build", ".gradle/kotlin/errors/*.log",
                    ".kotlin/errors/*.log", "build/reports/kotlin-build/*.txt")
        return {file for pattern in patterns for file in project.glob(pattern)}

    before = outputs()
    # Even help emits a Kotlin build report. Keep it and task history out of the clean build.
    with tempfile.TemporaryDirectory(prefix="reflekt-preflight-") as cache:
        command = [*gradle, "--no-build-cache", "--project-cache-dir", cache,
                   *(f"-P{value}" for value in properties), "-PpreflightCompile=true",
                   f"-Pkotlin.build.report.file.output_dir={Path(cache) / 'reports'}"]
        resolve_only(command, project, throttled_classpath)
    changed = outputs() - before
    if changed:
        raise RuntimeError(f"Gradle help left consumer state: {sorted(map(str, changed))}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path)
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument("-p", dest="consumer", type=Path)
    selection.add_argument("--devkit", action="store_true", help="Resolve compiler JAR inputs without running tasks")
    parser.add_argument("-P", dest="properties", action="append", default=[])
    args = parser.parse_args()
    folder = args.checkout.resolve()
    if args.consumer:
        consumer_help([wrapper(folder)], args.consumer.resolve(), args.properties)
    elif args.properties:
        parser.error("-P requires a consumer project (-p)")
    else:
        resolve_only([wrapper(folder)], folder, throttled_classpath, devkit=args.devkit)
