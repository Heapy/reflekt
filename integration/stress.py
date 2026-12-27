"""Verify JVM classfile limits and incremental replacement of large generated indexes."""
import argparse
import re
import subprocess
from zipfile import ZipFile

import bytecode_partitions
from benchmark_inputs import ROOT, consumer
from classfiles import inspect, prepare_verifier

CASES = ("members", "table", "nested", "facade", "generic", "boundaries")
PREFIX = "package stress\n\n"


def source(case, count):
    if case == "generic":
        rows = [f"    var row{i}: T = initial\n    fun <R> pair{i}(other: R) = row{i} to other" for i in range(count)]
        return "class Generic<T>(initial: T) {\n" + "\n".join(rows) + "\n}"
    if case == "members":
        methods = [f"    fun member{i}(values: List<Int>, increment: Int = 7) = values.first() + increment + {i}"
                   for i in range(count)]
        return "class Many {\n" + "\n".join(methods) + "\n}"
    if case == "facade":
        return "\n".join(f"fun top{i}(values: List<Int>) = values.first() + {i}" for i in range(count))
    if case == "nested":
        return "class Outer {\n" + "\n".join(f"    class NestedDeclarationNumber{i}" for i in range(count)) + "\n}"
    return "class Grid : javax.swing.JTable()"


def check(case, count):
    if case == "generic":
        return f"""
    val generic = Generic("first")
    val type = generic::class
    val parameters = type.typeParameters
    val row = type.members.single {{ it.name == "row{count - 1}" }}
    check(row.returnType.classifier == parameters.single())
    val pair = type.members.single {{ it.name == "pair{count - 1}" }}
    check(pair.returnType.arguments.map {{ it.type!!.classifier }} == parameters + pair.typeParameters)
    check(pair.call(generic, 5) == ("first" to 5))"""
    if case == "members":
        return f"""
    val target = Many()
    val members = target::class.members.filter {{ it.name.startsWith("member") }}
    check(members.size == {count})
    for (fn in members) {{
        val i = fn.name.removePrefix("member").toInt()
        check(fn.call(target, listOf(20), 5) == 25 + i)
        val params = fn.parameters
        check(fn.callBy(mapOf(params[0] to target, params[1] to listOf(20))) == 27 + i)
    }}"""
    if case == "nested":
        return f"""
    check(Reflekt.findClass("stress.Outer.NestedDeclarationNumber0") != null)
    check(Reflekt.findClass("stress.Outer.NestedDeclarationNumber{count - 1}") != null)
    check(Reflekt.findClass("stress.Outer.NestedDeclarationNumber{count}") == null)
    check(Reflekt.types().count {{ it.qualifiedName!!.startsWith("stress.Outer.") }} == {count})"""
    if case == "facade":
        return f"""
    check(::top0.call(listOf(1)) == 1)
    check(::top{count - 1}.call(listOf(1)) == {count})"""
    return """
    val grid = checkNotNull(Reflekt.findClass("stress.Grid"))
    check(grid.isFinal)
    check(grid.constructors.single().call() is Grid)"""


def verify_incremental(report, cases):
    # Table.kt is a large, unchanged control. Rebuilding every provider would also pass the JAR checks.
    expected = {"Main.kt", *(f"{case.capitalize()}.kt" for case in cases if case != "table")}
    files = set(re.findall(r"^    stress/src/main/kotlin/(\S+\.kt) <- ", report, re.MULTILINE))
    if "Incremental compilation completed" not in report or files != expected:
        raise RuntimeError(f"Expected incremental edit of {sorted(expected)}, got {sorted(files)}\n{report[-4096:]}")


def run(version, cases):
    prepare_verifier()
    if "boundaries" in cases:
        bytecode_partitions.run(version)
        cases = tuple(case for case in cases if case != "boundaries")
        if not cases:
            return
    with consumer("limits-") as project:
        with (project / "settings.gradle.kts").open("a") as script:
            script.write('\ninclude("stress")\n')
        module = project / "stress"
        folder = module / "src/main/kotlin"
        folder.mkdir(parents=True)
        (module / "build.gradle.kts").write_text("""
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
reflekt { dsl.set(true) }
application {
    mainClass = "stress.MainKt"
    applicationDefaultJvmArgs = listOf("-Xverify:all", "-Djava.awt.headless=true")
}
""")
        command = [ROOT / "gradlew", "-p", project, "--console=plain", "--no-build-cache",
                   "-Pkotlin.incremental=true", f"-Pcompiler={version}"]
        reports = project / "build/reports/kotlin-build"
        for small in (False, True):
            # Main.kt must change even for a standalone --cases table run.
            stage = "replacement" if small else "original"
            checks = [f'    println("Checking {stage} providers")']
            for case in cases:
                count = 1 if small else {"nested": 2000, "generic": 100}.get(case, 600)
                (folder / f"{case.capitalize()}.kt").write_text(PREFIX + source(case, count) + "\n")
                checks.append(check(case, count))
            (folder / "Main.kt").write_text(PREFIX + "import io.heapy.reflekt.Reflekt\n\nfun main() {\n" +
                                            "\n".join(checks) + "\n}\n")
            for old in reports.glob("*.txt"):
                old.unlink()
            subprocess.run([*command, ":stress:jar", ":stress:run"], check=True)
            if small:
                report, = reports.glob("*.txt")
                verify_incremental(report.read_text(), cases)
            archive = module / "build/libs/stress.jar"
            metrics = inspect("limits", archive)
            print(f"{stage} {version}: {metrics.summary()} {metrics.limits()}", flush=True)
            with ZipFile(archive) as jar:
                providers = {name for name in jar.namelist() if name.startswith("stress/ReflektIndex_")
                             and "$" not in name}
                if small and len(providers) != len(cases) + 1:
                    raise RuntimeError(f"Stale index providers after incremental edit: {providers}")
        print(f"JVM limits passed on {version} for {cases}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", nargs="?", default="2.5.0")
    parser.add_argument("--cases", choices=CASES, nargs="+", default=CASES)
    args = parser.parse_args()
    run(args.version, args.cases)
