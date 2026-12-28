"""Exercise an external consumer under the selected JVM and wrapper distribution."""
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from zipfile import ZipFile

from gradle_distribution import wrapper

ROOT = Path(__file__).resolve().parents[2]
VERSION = re.search(r"^version=(.+)$", (ROOT / "gradle.properties").read_text(), re.M)[1]
SUBJECT = '''package sample

annotation class Label(val value: String, val origin: String = "default")

@Label("TOKEN")
class Subject(private val text: String = "TOKEN") {
    fun render() = text
}
'''
MAIN = '''package sample

import io.heapy.reflekt.Reflekt

fun main() {
    val type = requireNotNull(Reflekt.findClass("sample.Subject"))
    val label = type.annotations.filterIsInstance<Label>().single()
    check(label.origin == "default")
    val subject = type.constructors.single().callBy(emptyMap())
    val method = type.members.single { it.name == "render" }
    println("OBSERVED " + label.value + "/" + method.call(subject))
    for (name in listOf("java.version", "java.runtime.version", "java.vendor", "java.vm.name", "java.vendor.version",
        "os.name", "os.version", "os.arch")) println("ENV " + name + "=" + System.getProperty(name))
}
'''


def require(value, message):
    if not value:
        raise AssertionError(message)


def runtime_version(case):
    release = case["runtime"] if case["vm"] == "openj9" else case["release"].removeprefix("jdk-")
    return release.partition("+")[0]


def check_version(case, env):
    require(env["java.version"] == runtime_version(case), f"Unexpected JDK version: {env}")
    if case["vm"] == "openj9":
        require(env["java.runtime.version"] == case["runtime"], f"Wrong OpenJDK build: {env}")
        require(env["java.vendor.version"] == case["release"].removeprefix("jdk-"), f"Wrong Semeru build: {env}")


def project(folder, kotlin, jdk, gradle, repository):
    repo = repository.as_uri()
    wrapper(folder, gradle)
    (folder / "settings.gradle").write_text(f"""
pluginManagement {{
    repositories {{
        maven {{ url = uri('{repo}') }}
        mavenCentral()
        gradlePluginPortal()
    }}
}}
dependencyResolutionManagement {{
    repositories {{
        maven {{ url = uri('{repo}') }}
        mavenCentral()
    }}
}}
buildCache {{ local {{ directory = new File(settingsDir, "local-cache") }} }}
rootProject.name = 'compatibility'
""")
    (folder / "build.gradle").write_text(f"""
plugins {{
    id 'org.jetbrains.kotlin.jvm' version '{kotlin}'
    id 'io.heapy.reflekt' version '{VERSION}'
}}
kotlin {{ jvmToolchain({jdk}) }}
reflekt {{ dsl.set(true) }}
tasks.named('jar') {{
    preserveFileTimestamps = false
    reproducibleFileOrder = true
}}
tasks.register('sample', JavaExec) {{
    classpath = files(tasks.named('jar')) + configurations.runtimeClasspath
    mainClass = 'sample.MainKt'
}}
""")
    (folder / "gradle.properties").write_text("""kotlin.compiler.execution.strategy=in-process
kotlin.daemon.useFallbackStrategy=false
kotlin.incremental=true
kotlin.build.report.output=file
kotlin.build.report.verbose=true
org.gradle.java.installations.auto-detect=false
org.gradle.java.installations.auto-download=false
org.gradle.java.installations.fromEnv=JAVA_HOME
""")
    main = folder / "src/main/kotlin"
    main.mkdir(parents=True)
    (main / "Main.kt").write_text(MAIN)
    return main / "Subject.kt"


def distribution_banner(script, gradle):
    # The wrapper retries in the same JVM, which can retain a failed DNS lookup.
    download = f"Downloading https://services.gradle.org/distributions/gradle-{gradle}-bin.zip"
    failure = 'Exception in thread "main" java.net.UnknownHostException: services.gradle.org'
    for attempt, delay in enumerate((30, 90, None), 1):
        command = [str(script), "--console=plain", "--version"]
        result = subprocess.run(command, cwd=script.parent, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, errors="replace")
        output = result.stdout
        lines = output.splitlines()
        dns = (download in lines and failure in lines and "org.gradle.wrapper.Download.download(" in output
               and not re.search(r"^(> Task |e: |FAILURE: |Verification of Gradle distribution failed)", output, re.M))
        retry = result.returncode != 0 and delay is not None and dns
        log = script.parent / (f"version-{attempt}.log" if retry else "version.log")
        log.write_text(output)
        if not retry:
            require(result.returncode == 0 and not re.search(r"^e: ", output, re.M), f"See {log}\n{output[-2500:]}")
            return output
        print(f"Gradle distribution DNS failure in {log}. Retrying --version in {delay}s.", flush=True)
        time.sleep(delay)


def exercise(kotlin, jdk, gradle, pinned=None, repository=ROOT / "build/repo"):
    folder = Path(tempfile.mkdtemp(prefix=f"compat-{kotlin}-{gradle}-{jdk}-", dir=ROOT / "build"))
    print(f"Evidence: {folder}", flush=True)
    wrapper = folder / ("gradlew.bat" if os.name == "nt" else "gradlew")
    subject = project(folder, kotlin, jdk, gradle, repository)
    report = {"kotlin": kotlin, "gradle": gradle, "jdk": jdk, "pinned": pinned, "steps": {}}

    def invoke(tag, *args):
        path = folder / f"{tag}.log"
        with path.open("wb") as stream:
            result = subprocess.run([str(wrapper), "--console=plain", *args], cwd=folder, stdout=stream, stderr=subprocess.STDOUT)
        output = path.read_text(errors="replace")
        require(result.returncode == 0 and not re.search(r"^e: ", output, re.M), f"See {path}\n{output[-2500:]}")
        return output

    def step(tag, token, *args):
        subject.write_text(SUBJECT.replace("TOKEN", token))
        output = invoke(tag, *args, "sample")
        require(f"OBSERVED {token}/{token}" in output.splitlines(), f"Wrong indexed result for {tag}")
        expected = " FROM-CACHE" if tag == "cached" else ""
        for task in ("compileKotlin", "indexReflekt"):
            require(f"> Task :{task}{expected}" in output.splitlines(), f"Unexpected {task} outcome for {tag}")
        if tag != "cached":
            [file] = (folder / "build/reports/kotlin-build").glob("*.txt")
            trace = file.rename(folder / f"{tag}.txt").read_text().replace("\\", "/")
            incremental = tag == "edited"
            require(("Non-incremental compilation" not in trace) == incremental, f"Unexpected compiler mode for {tag}")
            if incremental:
                require("Incremental compilation completed" in trace, "No incremental report")
            sources = set(re.findall(r"^    src/main/kotlin/(\w+\.kt)(?: <-.*)?$", trace, re.M))
            require(sources == ({"Subject.kt"} if incremental else {"Subject.kt", "Main.kt"}), f"{tag}: {sources}")
        jar = folder / "build/libs/compatibility.jar"
        with ZipFile(jar) as archive:
            require(int.from_bytes(archive.read("sample/Subject.class")[6:8], "big") == 44 + jdk,
                    f"Wrong JVM target for {jdk}")
            require(archive.read("META-INF/services/io.heapy.reflekt.index.ReflektIndex").strip(), "No linked index")
        env = dict(re.findall(r"^ENV ([^=]+)=(.+)$", output, re.M))
        require(int(env["java.version"].split(".", 1)[0]) == jdk, f"Wrong JVM: {env}")
        if pinned:
            check_version(pinned, env)
            vendors = " ".join((env["java.vendor"], env["java.vendor.version"], env["java.vm.name"])).lower()
            vm = "openj9" if "openj9" in vendors else "graalvm" if "graalvm" in vendors else "hotspot"
            arch = {"aarch64": "arm64", "amd64": "x64", "x86_64": "x64"}.get(env["os.arch"])
            host = {"Linux": "linux", "Windows": "windows", "Mac": "macos"}.get(env["os.name"].split()[0])
            require((vm, arch, host) == (pinned["vm"], pinned["arch"], pinned["os"]), f"Unexpected host: {env}")
        digest = sha256(jar.read_bytes()).hexdigest()
        report["steps"][tag] = {"environment": env, "jar": digest}
        (folder / "result.json").write_text(json.dumps(report, indent=2) + "\n")
        print(f"{tag}: {token}/{token}, {digest}", flush=True)
        return digest

    banner = distribution_banner(wrapper, gradle)
    require("Gradle " + gradle in banner.splitlines(), f"Wrong Gradle distribution: {banner}")
    clean = step("clean", "first", "clean", "--build-cache")
    edited = step("edited", "second", "--build-cache")
    require(clean != edited, "Edit did not change artifact")
    require(step("cached", "second", "clean", "--build-cache") == edited, "Cache restoration differs")
    require(step("rebuilt", "second", "clean", "--no-build-cache") == edited, "Clean bytecode differs")
