"""Recompile a producer and an application with two real plugin/runtime publications."""
from pathlib import Path
import re
import shlex

from . import GROUP, VERSION, checkout, gradle, require
from .site import examples

FORMAT = "shared/io/heapy/reflekt/contract/IndexFormat.kt"
LIBRARY = '''package domain
class User(val name: String = "Ada") {
    var count: Int = 0
    fun fail(): Nothing {
        count++
        throw IllegalStateException("side effect")
    }
}
'''
APP = '''package sample

import domain.User
import io.heapy.reflekt.Reflekt

fun main() {
    val type = requireNotNull(Reflekt.findClass("domain.User"))
    val user = type.constructors.single().callBy(emptyMap()) as User
    check(user.name == "Ada")
    check(type.members.none { it.name == "absent" })
    val failure = runCatching { type.members.single { it.name == "fail" }.call(user) }.exceptionOrNull()
    check(generateSequence(failure) { it.cause }.last().message == "side effect")
    check(user.count == 1)
    println("migration OK")
}
'''


def previous(work):
    # A controlled change of the index contract. Keep source semantics, dependencies and versions fixed.
    project = checkout(work / "previous")
    file = project / FORMAT
    source = file.read_text()
    current = int(re.search(r"const val VERSION = (\d+)", source)[1])
    require(f"Format {current} " in (project / "docs/migration.html").read_text(), "Undocumented generated format")
    file.write_text(source.replace(f"const val VERSION = {current}", f"const val VERSION = {current - 1}"))
    gradle(project, work / "previous.log", "publishAllPublicationsToFixtureRepository")
    return current, project / "build/repo"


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
    (app / "gradle.properties").write_text("kotlin.build.report.output=file\nkotlin.build.report.verbose=true\n")
    old = (f"-Prepository={old_repo}", f"-Pproducer={area / 'before'}")
    new = (f"-Prepository={new_repo}", f"-Pproducer={area / 'after'}")
    normal = ["run", "linked", "--continue"]
    mismatch = f"Expected {current}, found {current - 1}."

    def check(tag, args):
        result = gradle(app, area / (tag + ".log"), *args, *normal)
        require(result.splitlines().count("migration OK") == 2, f"{tag} needs ordinary and linked execution")

    gradle(lib, area / "old-library.log", *old, "publishSamplePublicationToTestRepository")
    check("old-consumer", old)
    result = gradle(app, area / "mixed-runtime.log", *new[:1], old[1], f"-PoldCore={old_repo}",
                    "clean", "compileKotlin", failure=mismatch)
    require("> Task :compileKotlin FAILED" in result and "Reflekt index format mismatch" in result and
            "Internal compiler error" not in result, "The compiler must diagnose the old runtime")
    result = gradle(app, area / "mixed-producer.log", new[0], old[1], "clean", *normal, failure=mismatch)
    require(all(f"> Task :{task} FAILED" in result for task in ("run", "linked")) and
            result.count(mismatch) >= 2 and "migration OK" not in result, "A stale producer escaped a runtime path")

    gradle(lib, area / "new-library.log", *new, "clean", "publishSamplePublicationToTestRepository")
    rebuild, dependencies = [shlex.split(line)[1:] for line in examples()["upgrade"].splitlines()]
    result = gradle(app, area / "upgrade.log", *new, *rebuild, *normal)
    require(result.splitlines().count("migration OK") == 2, "Rebuilding did not restore both application paths")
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
    require(result.splitlines().count("migration restored") == 2 and "Incremental compilation completed" in trace and
            "Non-incremental compilation" not in trace and "Main.kt" in trace, "No incremental recovery after rebuilding")
