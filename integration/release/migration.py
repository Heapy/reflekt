"""Recompile a producer and an application with two real plugin/runtime publications."""
from io import BytesIO
import json
from pathlib import Path
import re
import shlex
import subprocess
from zipfile import ZipFile

from . import GROUP, ROOT, VERSION, gradle, require
from .site import examples

FORMAT = "shared/io/heapy/reflekt/contract/IndexFormat.kt"
LIBRARY = '''package domain
class User(val name: String = "Ada") {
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

import domain.User
import kotlin.reflect.typeOf
import kotlin.reflect.full.isSubtypeOf
import io.heapy.reflekt.Reflekt

fun main() {
    val type = requireNotNull(Reflekt.findClass("domain.User"))
    val user = type.constructors.single().callBy(emptyMap()) as User
    check(user.name == "Ada")
    check(type.members.none { it.name == "absent" })
    val failure = runCatching { type.members.single { it.name == "fail" }.call(user) }.exceptionOrNull()
    check(generateSequence(failure) { it.cause }.last().message == "side effect")
    check(user.count == 1)
    fun bottom(name: String) = type.members.single { it.name == name }
        .returnType.arguments.last().type!!.isSubtypeOf(typeOf<String?>())
    println("migration OK ${bottom("missing")} ${bottom("foreign")}")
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


def executions(output, marker, failed=False):
    if failed:
        require("migration OK" not in output, "An incompatible producer escaped a runtime path")
    for task in ("run", "linked"):
        header = f"> Task :{task}" + (" FAILED" if failed else "")
        result = re.search(rf"^{header}\n(.*?)(?=^> Task |^FAILURE:|\Z)", output, re.M | re.S)
        lines = result[1].splitlines() if result else []
        if failed:
            require(any("Reflekt index format mismatch" in line and marker in line for line in lines),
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
        if (providers.gradleProperty('oldCore').isPresent()) {{
            exclusiveContent {{
                forRepository {{ maven {{ url = uri(providers.gradleProperty('oldCore').get()) }} }}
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
    for project, code in ((lib, LIBRARY), (app, APP)):
        source = project / "src/main/kotlin/Main.kt"
        source.parent.mkdir(parents=True)
        source.write_text(code)
        # Both plugin versions run in-process. Use one bounded daemon for this upgrade, separate
        # from the single-version SPI probe and the Kotlin DSL examples.
        (project / "gradle.properties").write_text(
            "org.gradle.jvmargs=-Xmx512m -XX:MaxMetaspaceSize=512m -Dfile.encoding=UTF-8\n"
            "kotlin.build.report.output=file\nkotlin.build.report.verbose=true\n")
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

    # Both sides must distinguish Kotlin Nothing from java.lang.Void in generic signatures.
    expected = "migration OK true false"
    gradle(lib, area / "old-library.log", *old, "publishSamplePublicationToTestRepository")
    executions(gradle(app, area / "old-consumer.log", *old, *normal), expected)
    result = gradle(app, area / "mixed-runtime.log", *new[:1], old[1], f"-PoldCore={old_repo}",
                    "clean", "compileKotlin", failure=mismatch)
    require("> Task :compileKotlin FAILED" in result and "Reflekt index format mismatch" in result and
            "Internal compiler error" not in result, "The compiler must diagnose the old runtime")

    def reject_producer(log, consumer, producer, reason):
        output = gradle(app, area / log, consumer[0], producer[1], "clean", *normal, failure=reason)
        executions(output, reason, failed=True)

    reject_producer("mixed-producer.log", new, old, mismatch)
    gradle(lib, area / "new-library.log", *new, "clean", "publishSamplePublicationToTestRepository")
    reject_producer("old-app-new-producer.log", old, new, f"Expected {current - 1}, found {current}.")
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
