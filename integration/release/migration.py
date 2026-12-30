"""Recompile a producer and an application with two real plugin/runtime publications."""
from io import BytesIO
import json
from pathlib import Path
import re
import shlex
import subprocess
from zipfile import ZipFile

from . import GROUP, ROOT, VERSION, daemon_profile, gradle, incremental_settings, require
from .site import examples

FORMAT = "shared/io/heapy/reflekt/contract/IndexFormat.kt"
LIBRARY = '''package domain
open class Base {
    fun greet(user: User) = "Hello ${user.name}"
}
interface Greeter {
    fun greet(user: User): String
}
class Delivery(val enabled: Boolean, val amount: Int, val label: String)
object Loads { var count = 0 }
enum class Gate { READY; init { Loads.count++ } }
annotation class Mark(val gate: Gate)
open class Store<T> {
    var saved: T? = null
    fun put(value: T) { saved = value }
}
class User(val name: String = "Ada") {
    fun rank(offset: Int, factor: Int) = (name.length + offset) * factor
    @Mark(Gate.READY) fun tagged() = name
    fun <T> missing(value: T): Pair<T, Nothing?> = value to null
    fun <T> foreign(value: T): Pair<T, Void?> = value to null
    var count: Int = 0
    fun fail(): Nothing {
        count++
        throw IllegalStateException("side effect")
    }
}
'''
APP = '''package sample

import domain.Base
import domain.Greeter
import domain.User
import kotlin.reflect.typeOf
import kotlin.reflect.full.isSubtypeOf
import io.heapy.reflekt.Reflekt

class Welcome : Base(), Greeter
@JvmInline value class Code(val value: Int)
class Codes : domain.Store<Code>()

fun main() {
    val type = requireNotNull(Reflekt.findClass("domain.User"))
    val user = type.constructors.single().callBy(emptyMap()) as User
    check(user.name == "Ada")
    val rank = type.members.single { it.name == "rank" }
    check(rank.call(user, 4.toByte(), 6.toShort()) == 42)
    val beforeRead = domain.Loads.count
    val marker = type.members.single { it.name == "tagged" }.annotations.single() as domain.Mark
    check(marker.gate.name == "READY" && domain.Loads.count == 1)
    val codes = Codes()
    val put = requireNotNull(Reflekt.findClass("sample.Codes")).members.single { it.name == "put" }
    put.call(codes, Code(42))
    check(codes.saved!!.value == 42)
    val delivery = requireNotNull(Reflekt.findClass("domain.Delivery"))
    @Suppress("UNCHECKED_CAST")
    val create = delivery.constructors.single() as Function3<Any?, Any?, Any?, *>
    check(runCatching { create(null, 2, "wrong") }.exceptionOrNull() is IllegalArgumentException)
    check((create(true, 3.toByte(), "ok") as domain.Delivery).amount == 3)
    val welcome = requireNotNull(Reflekt.findClass("sample.Welcome"))
    val greet = welcome.members.single { it.name == "greet" }
    check(greet.parameters.first().type.classifier == Welcome::class)
    check(greet.call(Welcome(), user) == "Hello Ada")
    check(type.members.none { it.name == "absent" })
    val failure = runCatching { type.members.single { it.name == "fail" }.call(user) }.exceptionOrNull()
    check(generateSequence(failure) { it.cause }.last().message == "side effect")
    check(user.count == 1)
    fun bottom(name: String) = type.members.single { it.name == name }
        .returnType.arguments.last().type!!.isSubtypeOf(typeOf<String?>())
    println("migration OK ${bottom("missing")} ${bottom("foreign")} loaded=$beforeRead")
}
'''


def index_format(source):
    declarations = re.findall(r"^\s*const val VERSION\s*=\s*(\d+)\s*(?://.*)?$", source, re.M)
    require(len(declarations) == 1, f"Expected exactly one numeric VERSION in {FORMAT}")
    return int(declarations[0])


def previous(work):
    """Choose the last complete first-parent tree before this index format appeared."""
    current = index_format((ROOT / FORMAT).read_text())
    require(f"Format {current} " in (ROOT / "docs/migration.html").read_text(), "Undocumented generated format")

    def git(*args):
        return subprocess.check_output(["git", *args], cwd=ROOT, text=True).strip()

    # Start with HEAD for a local, uncommitted bump. Unrelated commits can follow a
    # format change, so the prior tree is the parent of the change, not the last edit.
    history = git("log", "--first-parent", "--format=%P", "--", FORMAT).splitlines()
    candidates = [git("rev-parse", "HEAD"), *(parents.split()[0] for parents in history if parents)]
    for revision in candidates:
        old = index_format(git("show", f"{revision}:{FORMAT}"))
        if old != current:
            break
    else:
        raise AssertionError(f"Missing history before format {current}. Check out with fetch-depth: 0")
    require(old + 1 == current, f"Expected format {current - 1} before {current}, found {old}")

    # git archive filters paths relative to its working directory. Export the entire selected tree.
    archive = subprocess.check_output(["git", "archive", "--format=zip", revision], cwd=git("rev-parse", "--show-toplevel"))
    project = work / "previous"
    with ZipFile(BytesIO(archive)) as files:
        files.extractall(project)
    require(index_format((project / FORMAT).read_text()) == old, "Unexpected archived format")
    report = {"revision": revision, "previous": old, "current": current}
    (work / "migration.json").write_text(json.dumps(report, indent=2) + "\n")
    return current, project


def task_output(output, task, failed):
    sections = re.findall(r"^> Task :(\S+)([^\n]*)\n(.*?)(?=^> Task |^FAILURE:|\Z)", output, re.M | re.S)
    blocks = [(i, status, body) for i, (name, status, body) in enumerate(sections) if name == task]
    if not blocks or blocks[-1][1] != (" FAILED" if failed else ""):
        return []
    # Gradle can flush the diagnostic before printing a second task header with FAILED.
    if len(blocks) > 1 and not (failed and len(blocks) == 2 and not blocks[0][1] and blocks[0][0] + 1 == blocks[1][0]):
        return []
    return [line for _, _, body in blocks for line in body.splitlines()]


def compiler_failure(output, reason):
    errors = [line for line in task_output(output, "compileKotlin", True) if line.startswith("e: ")]
    expected = f"e: Reflekt index format mismatch in compile classpath. {reason}"
    require(len(errors) == 1 and (errors[0] == expected or errors[0].startswith(expected + " ")) and
            "Internal compiler error" not in output, f"The compiler must diagnose the mismatched core with {reason!r}")


def executions(output, marker, failed=False):
    if failed:
        require("migration OK" not in output, "An incompatible producer escaped a runtime path")
    for task in ("run", "linked"):
        lines = task_output(output, task, failed)
        if failed:
            errors = [line for line in lines if line.startswith("Exception in thread ")]
            expected = (r'Exception in thread "main" java\.lang\.IllegalArgumentException: '
                        r'Reflekt index format mismatch in \S+\. ' + re.escape(marker) +
                        r' Align the compiler plugin and runtime, then rebuild all indexed modules\.')
            require(len(errors) == 1 and re.fullmatch(expected, errors[0]),
                    f"{task} did not reject the producer with {marker!r}")
        else:
            require(lines.count(marker) == 1, f"{task} did not report {marker!r} exactly once")


def migrate(work: Path, kotlin, current, old_repo, new_repo):
    area = work / f"migration-{kotlin}"
    plugins = f"""
plugins {{
    id 'org.jetbrains.kotlin.jvm' version '{kotlin}'
    id 'io.heapy.reflekt' version '{VERSION}'
"""
    settings = f"""
pluginManagement {{
    repositories {{
        maven {{ url = uri(providers.gradleProperty('repository').get()) }}
        mavenCentral()
        gradlePluginPortal()
    }}
}}
dependencyResolutionManagement {{
    repositories {{
        if (providers.gradleProperty('coreRepository').isPresent()) {{
            exclusiveContent {{
                forRepository {{ maven {{ url = uri(providers.gradleProperty('coreRepository').get()) }} }}
                filter {{ includeModule('{GROUP}', 'reflekt-core') }}
            }}
        }}
        maven {{ url = uri(providers.gradleProperty('repository').get()) }}
        maven {{ url = uri(providers.gradleProperty('producer').get()) }}
        mavenCentral()
    }}
}}
"""
    lib = area / "domain"
    app = area / "app"

    # Mixed classpaths load extra compiler classes before the clean rebuild.
    aligned = daemon_profile(area / "tmp")
    rejected = "-Dorg.gradle.jvmargs=" + daemon_profile(area / "failures")
    for project, code in ((lib, LIBRARY), (app, APP)):
        source = project / "src/main/kotlin/Main.kt"
        source.parent.mkdir(parents=True)
        source.write_text(code)
        incremental_settings(project, aligned)
        (project / "settings.gradle").write_text(settings + f"rootProject.name = '{project.name}'\n")
    (lib / "build.gradle").write_text(plugins + """
    id 'maven-publish'
}
group = 'probe'
version = '1'
publishing {
    repositories { maven { name = 'test'; url = uri(providers.gradleProperty('producer').get()) } }
    publications { sample(MavenPublication) { from components.java } }
}
""")
    (app / "build.gradle").write_text(plugins + """
    id 'application'
}
dependencies { implementation 'probe:domain:1' }
application { mainClass = 'sample.MainKt' }
reflekt {
    dsl.set(true)
    closedWorldMain.set('sample.MainKt')
}
tasks.register('linked', JavaExec) {
    classpath = files(tasks.named('compileReflektBootstrap'), tasks.named('jar')) + configurations.runtimeClasspath
    mainClass = 'ReflektBootstrap'
}
""")
    old = (f"-Prepository={old_repo}", f"-Pproducer={area / 'before'}")
    new = (f"-Prepository={new_repo}", f"-Pproducer={area / 'after'}")
    normal = ["run", "linked", "--continue", "--no-parallel"]
    mismatch = f"Expected {current}, found {current - 1}."
    reverse = f"Expected {current - 1}, found {current}."

    # Both sides must distinguish Kotlin Nothing from java.lang.Void in generic signatures.
    expected = "migration OK true false loaded=0"
    gradle(lib, area / "old-library.log", *old, "publishSamplePublicationToTestRepository")
    previous = expected if current > 46 else "migration OK true false loaded=1"
    executions(gradle(app, area / "old-consumer.log", *old, *normal), previous)

    def reject_producer(log, consumer, producer, reason):
        output = gradle(app, area / log, rejected, consumer[0], producer[1], "clean", *normal, failure=reason)
        executions(output, reason, failed=True)

    reject_producer("mixed-producer.log", new, old, mismatch)
    gradle(lib, area / "new-library.log", *new, "clean", "publishSamplePublicationToTestRepository")
    reject_producer("old-app-new-producer.log", old, new, reverse)

    # Keep the compiler and producer aligned. Override just the core on the application's classpath.
    def reject_core(log, compiler, core, reason):
        output = gradle(app, area / log, rejected, *compiler, f"-PcoreRepository={core}",
                        "clean", "compileKotlin", failure=reason)
        compiler_failure(output, reason)

    reject_core("mixed-runtime.log", new, old_repo, mismatch)
    reject_core("old-compiler-new-core.log", old, new_repo, reverse)
    rebuild, dependencies = [shlex.split(line)[1:] for line in examples()["upgrade"].splitlines()]
    result = gradle(app, area / "upgrade.log", *new, *rebuild, *normal)
    executions(result, expected)
    graph = gradle(app, area / "dependencies.log", *new, *(arg.replace(":app:", ":") for arg in dependencies))
    require("probe:domain:1" in graph and f"{GROUP}:reflekt-core:{VERSION}" in graph and
            "FAILED" not in graph, "Unresolved rebuilt runtime")
    reports = app / "build/reports/kotlin-build"
    before = set(reports.glob("*.txt"))
    source = app / "src/main/kotlin/Main.kt"
    source.write_text(APP.replace("migration OK", "migration restored"))
    result = gradle(app, area / "resume.log", *new, *normal)
    [report] = set(reports.glob("*.txt")) - before
    trace = report.read_text()
    executions(result, expected.replace("migration OK", "migration restored"))
    require("Incremental compilation completed" in trace and
            "Non-incremental compilation" not in trace and "Main.kt" in trace, "No incremental recovery after rebuilding")
