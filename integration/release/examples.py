"""Assemble consumers directly from the shipped guide, README and architecture snippets."""
from pathlib import Path
import re
import subprocess
from textwrap import indent

from decision_trace import TOTAL

from . import GROUP, KOTLIN, LITE, VERSION, gradle, require
from .site import examples


BYTECODE_SAMPLES = ("minimal", "unoptimized", "disabled")
SELECTED = """package perf
import io.heapy.reflekt.index.lookup

class Sample
class Excluded

fun main() {
    check(lookup.find("perf.Sample") == Sample::class)
    check(lookup.find("perf.Excluded") == null)
    check(Sample::class in lookup.all.types && Excluded::class !in lookup.all.types)
    println(Sample::class.simpleName)
}
"""


def verify_report(output):
    # Gradle repeats the task header when a worker resumes logging after another project.
    sections = re.findall(r"^> Task :report:compileKotlin\n(.*?)(?=^> Task |\Z)", output, re.M | re.S)
    require(sections, "Missing :report:compileKotlin output")
    rows = [match.groups() for section in sections for line in section.splitlines() if (match := TOTAL.search(line))]
    require(len(rows) == 1, f"Expected one compilation report for :report, got {rows}")
    calls, *counts = map(int, rows[0][:-1])
    require(calls > 0 and calls == sum(counts) and rows[0][-1] == "100.0%", f"Unexpected :report totals {rows}")


def verify_rewrites(name, bytecode):
    # A member lookup tests fusion. A separate literal isInstance tests direct invocation independently.
    operations = "io/heapy/reflekt/runtime/ClassOperationsKt."
    expected = {
        operations + "indexedSingleMember": name == "minimal",
        operations + "indexedClassValue": name == "unoptimized",
        "io/heapy/reflekt/resolution/CallableResolverKt.indexedCallable": name != "disabled",
        "kotlin/reflect/KClass.getMembers": name == "disabled",
        "kotlin/reflect/KClass.isInstance": name != "minimal",
    }
    calls = set(re.findall(r"^\s*\d+:\s+invoke\w+ .*// (?:Interface)?Method (\S+):", bytecode, re.M))
    for method, present in expected.items():
        require((method in calls) == present, f"{name} expected {method} presence={present}, got {sorted(calls)}")
    direct = re.search(r"^\s*\d+:\s+instanceof\s+#\d+\s+// class Counter$", bytecode, re.M)
    require(bool(direct) == (name == "minimal"), f"Unexpected {name} literal isInstance lowering")


def guide_program(s):
    # Supply a shared package and the supporting declarations used in the guide.
    imports = ["import io.heapy.reflekt.*", "import kotlin.reflect.typeOf"]
    statements = []
    declarations = ["annotation class Get", "annotation class Inject", "sealed class Change { object Insert : Change() }"]
    for key in ("objects", "classes", "names", "functions", "filters", "user", "constructor", "named",
                "factories", "methods", "age", "copy", "cast", "generic", "dynamic"):
        code = s[key]
        if code.startswith("import "):
            header, code = code.split("\n\n", 1)
            imports.append(header)
        if key in ("objects", "classes", "functions", "user", "generic"):
            declaration, code = code.split("\n\n", 1)
            declarations.append(declaration)
        if key == "dynamic":
            code = "run {\n" + indent(code, "    ") + "\n}"
        statements.append(code)
    statements.append('''check(handlers.map { it.handle() }.sorted() == listOf("local", "remote"))
check(types.single().kClass == Echo::class)
check(transforms.single()("hello") == "HELLO")
check(factories.single()("hello").handle() == "hello")
check(user.age == 31 && ana.age == 42 && older.age == 43 && echo?.text == "hello")
check("copy" in members)
println("guide OK")''')
    return ("package demo\n" + "\n".join(imports) + "\n\n" + "\n\n".join(declarations) +
            "\n\nfun main() {\n" + indent("\n".join(statements), "    ") + "\n}\n")


def consumer(work: Path, repo: Path, kotlin: str):
    s = examples()
    project = work / f"examples-{kotlin}"
    project.mkdir()
    settings = s["local_settings"].replace("/path/to/reflekt/build/repo", repo.as_posix())
    build = s["local_build"].replace(KOTLIN[-1], kotlin)
    plugins = s["full_after"].split("\n\n")[0]
    counter = s["counter"].split("\n\n", 1)[1]
    lite = s["counter"].replace("counter.javaClass.kotlin", "counter.javaClass.asLite")
    handlers = s["handlers"]
    declaration, invocation = handlers.split("\n\nfun main()", 1)
    manual = declaration.replace("import io.heapy.reflekt.Reflekt", "") + "\n\nfun main()" + invocation.replace(
        indent(s["discovered_list"], "    "), indent(s["manual_list"], "    "))
    require(s["manual_list"].splitlines()[0] in manual, "Guide list and runnable sample diverge")
    lite_imports, lite_call = s["lite_constructor"].split("\n\n")
    lite_program = (lite_imports + "\n" + s["user"].split("\n\n")[0] + "\nfun main() {\n" + lite_call +
                    '\ncheck(item.name == "Ada" && item.age == 42)\nprintln("lite OK")\n}')
    run = s["readme"] + "\nfun main() = start()"
    no_opt = s["optimizations"].replace("\n\n", "\n" + plugins + "\n\n", 1)
    report = s["report_import"].replace("\n\n", "\n" + plugins + "\n\n", 1)
    # Full, Lite and discovery are independent runtime switches. The plain baselines omit the plugin.
    cases = {
        "minimal": (build, counter, "42", ""),
        "javaHandle": (plugins, s["java_handle"] + """
class Widget { fun run() = "java OK" }
fun main() = println(JavaBridge.call(handle, Widget()))""", "java OK", ""),
        "beforeFull": (s["full_before"], counter, "42", "plain full"),
        "beforeLite": (s["lite_before"], lite, "42", "plain lite"),
        "bareAdapter": ('plugins { kotlin("jvm") }\n' +
                        f'dependencies {{ implementation("{GROUP}:reflekt-lite:{VERSION}") }}', lite, "42", "bare lite"),
        "manual": ('plugins { kotlin("jvm") }', manual, "[audit, echo]", "plain"),
        "full": (s["full_after"], counter, "42", "full"),
        "lite": (s["lite_after"], lite, "42", "lite"),
        "dsl": (plugins + "\nreflekt { dsl.set(true) }", handlers, "[audit, echo]", "dsl"),
        "fullLite": (s["lite_after"] + "\n" + s["fallback"], lite_program, "lite OK", "full lite"),
        "fullDsl": (plugins + "\n" + s["migrate"] + "\nreflekt { dsl.set(true) }", run, "ready", "full dsl"),
        "liteDsl": (s["lite_after"] + "\nreflekt { dsl.set(true) }", run, "ready", "lite dsl"),
        "combined": (plugins + "\n" + s["features"] + "\n" + s["report"], guide_program(s), "guide OK", "full lite dsl"),
        "report": (report, counter, "42", ""),
        "unoptimized": (no_opt, counter, "42", ""),
        "disabled": (s["full_after"] + "\n" + s["disable"], counter, "42", "full"),
        "selected": (plugins + "\n" + s["perf_index"], SELECTED, "Sample", ""),
        "closed": (plugins + "\n" + s["closed"], "package demo\n" + s["user"].split("\n\n")[0] +
                   '\nfun main() = println(User("Ada").age)', "42", ""),
    }
    names = [name for name in cases if name != "minimal"]
    (project / "settings.gradle.kts").write_text(settings + '\nrootProject.name = "minimal"\ninclude(' +
                                                 ", ".join(f'"{name}"' for name in names) + ')\n')
    expected = []
    for name, (script, sample, answer, flags) in cases.items():
        folder = project if name == "minimal" else project / name
        source = folder / "src/main/kotlin/Main.kt"
        source.parent.mkdir(parents=True)
        if name == "javaHandle":
            bridge = folder / "src/main/java/JavaBridge.java"
            bridge.parent.mkdir()
            bridge.write_text("""import kotlin.reflect.KCallable;

public final class JavaBridge {
    public static Object call(KCallable<?> handle, Object receiver) {
        return handle.call(receiver);
    }
}
""")
        if name in BYTECODE_SAMPLES:
            sample += "\nfun direct(value: Any) = Counter::class.isInstance(value)"
        source.write_text(sample + "\n")
        package = re.search(r"^package (\S+)", sample, re.M)
        main = (package[1] + "." if package else "") + "MainKt"
        cp = 'files(tasks.named("jar")) + configurations.runtimeClasspath.get()'
        if name == "closed":
            cp = 'files(tasks.named("compileReflektBootstrap")) + ' + cp
            main = "ReflektBootstrap"
        script += f'''
tasks.register<JavaExec>("runDoc") {{
    classpath = {cp}
    mainClass.set("{main}")
    doFirst {{ println("JARS[{name}] " + classpath.files.map {{ it.name }}.sorted().joinToString(" ")) }}
    doLast {{ println("DONE[{name}]") }}
}}
'''
        (folder / "build.gradle.kts").write_text(script)
        expected.append((name, answer, flags.split()))
    # Release the samples' Kotlin DSL and compiler classes before loading the old plugin during migration.
    output = gradle(project, work / f"examples-{kotlin}.log", "runDoc", "--continue", "--no-parallel",
                    "--no-daemon", "--info")
    verify_report(output)
    for name in BYTECODE_SAMPLES:
        folder = project if name == "minimal" else project / name
        jar = folder / "build/libs" / f"{name}.jar"
        bytecode = subprocess.check_output(["javap", "-c", "-p", "-classpath", jar, "MainKt"], text=True)
        (work / f"examples-{kotlin}-{name}.log").write_text(bytecode)
        verify_rewrites(name, bytecode)
    for name, answer, flags in expected:
        match = re.search(rf"^JARS\[{name}\] ([^\n]+)\n(.*?)^DONE\[{name}\]$", output, re.M | re.S)
        require(match and answer in match[2].splitlines(), f"Wrong output for {name}: expected {answer}")
        jars = match[1].split()
        adapters = {f"reflekt-{lib}-{VERSION}.jar" for lib in ("core", "runtime")} if "plain" not in flags else set()
        for flag, module in (("full", "fallback"), ("lite", "lite"), ("dsl", "dsl")):
            if flag in flags and "plain" not in flags:
                adapters.add(f"reflekt-{module}-{VERSION}.jar")
        require({name for name in jars if name.startswith("reflekt-")} == adapters, f"Wrong modules for {name}: {jars}")
        for prefix, version, enabled in (("kotlin-reflect", kotlin, "full" in flags),
                                         ("kotlinx.reflect.lite", LITE, "lite" in flags),
                                         ("kotlin-stdlib", kotlin, True)):
            actual = [jar for jar in jars if jar.startswith(prefix + "-")]
            require(actual == ([f"{prefix}-{version}.jar"] if enabled else []), f"Unexpected {prefix} for {name}: {actual}")
        readers = [jar for jar in jars if jar.startswith("kotlin-metadata-jvm-")]
        if "lite" in flags:
            expected_reader = KOTLIN[0] if "bare" in flags else kotlin
            require(readers == [f"kotlin-metadata-jvm-{expected_reader}.jar"], f"Wrong reader for {name}: {readers}")
        else:
            require(not readers, f"Unexpected metadata reader for {name}: {readers}")
    return len(expected)


def portable_consumer(work, repo, kotlin):
    s = examples()
    project = work / f"portable-sample-{kotlin}"
    source = project / "src/commonMain/kotlin/Main.kt"
    source.parent.mkdir(parents=True)
    (project / "settings.gradle.kts").write_text(s["local_settings"].replace("/path/to/reflekt/build/repo", repo.as_posix()))
    script = s["portable_build"].replace(KOTLIN[-1], kotlin)
    script += '''
tasks.register<JavaExec>("runCatalog") {
    classpath = files(tasks.named("jvmJar")) + configurations.getByName("jvmRuntimeClasspath")
    mainClass.set("MainKt")
}
'''
    (project / "build.gradle.kts").write_text(script)
    declarations, call = s["portable_code"].rsplit("\n", 1)
    source.write_text(declarations + '\nfun main() {\n    ' + call + '\n    println("catalog OK")\n}\n')
    output = gradle(project, work / f"portable-sample-{kotlin}.log", "compileKotlinJs", "runCatalog", "--no-daemon")
    require("catalog OK" in output.splitlines(), "Portable example did not run")
