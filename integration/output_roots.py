"""Swap a dependency under a frozen client compiled with overlapping classpath and output paths."""
from argparse import ArgumentParser
import json
import os
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory

from compiler_audit import compile_source, register_providers
from compiler_mutation.plan import TOOLS, VERSIONS
from compiler_mutation.runner import JVM, execute

LIBRARY = """package rules
annotation class Policy(val level: String = "old", val groups: Array<String> = ["old"])
class Container { annotation class Nested(val level: String = "old") }
"""

CLIENT = """package app
import rules.*
@Policy @Container.Nested class Default
@Policy("fixed") class Explicit
fun main() {
    val policy = Default::class.annotations.filterIsInstance<Policy>().single()
    val fixed = Explicit::class.annotations.filterIsInstance<Policy>().single()
    val nested = Default::class.annotations.filterIsInstance<Container.Nested>().single()
    println(listOf(policy.level, policy.groups.toList(), nested.level, fixed.level, fixed.groups.toList()))
}
"""


def verify(cp, work):
    def compile_to(source, dest, plugin, dependencies=()):
        log = work / (dest.name + ".log")
        if compile_source(cp, source, dest, log, plugin, dependencies):
            raise RuntimeError(log.read_text())

    client = work / "Client.kt"
    client.write_text(CLIENT)
    for engine, plugin in (("full", None), ("indexed", cp["plugin"])):
        libraries = {}
        for value in ("old", "new"):
            source = work / "Policy.kt"
            source.write_text(LIBRARY.replace('"old"', f'"{value}"'))
            library = libraries[value] = work / f"{engine}-{value}"
            compile_to(source, library, plugin)
            if plugin:
                register_providers(library)
        for layout in (("sibling", "directory", "jar") if plugin else ("oracle",)):
            output = work / layout
            output.mkdir()
            dependency = libraries["old"]
            if layout == "directory":
                dependency = shutil.copytree(dependency, output / "vendor")
            elif layout == "jar":
                dependency = Path(shutil.make_archive(str(output / "vendor"), "zip", dependency))
                dependency = dependency.rename(output / "vendor.jar")
            compile_to(client, output, plugin, [dependency])
            if dependency.parent == output:
                # Exclude the compile-only copy from both service discovery and the runtime classpath.
                dependency.rename(work / f"retired-{layout}")
            if plugin:
                register_providers(output)
            for value, library in libraries.items():
                paths = [str(output), str(library), cp["runtime" if plugin else "full"]]
                log = work / f"{layout}-{value}.log"
                code = execute([*JVM, "-Xverify:all", "-cp", os.pathsep.join(paths), "app.ClientKt"], log, 30)
                expected = f"[{value}, [{value}], {value}, fixed, [{value}]]"
                if code or log.read_text().strip() != expected:
                    raise AssertionError(f"{layout}/{value} expected {expected}, got {log.read_text()}")


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=VERSIONS, required=True)
    args = parser.parse_args()
    inputs = json.loads((TOOLS / "build/type-relations.json").read_text())
    with TemporaryDirectory() as directory:
        verify(inputs[args.kotlin], Path(directory))
    print(f"Kotlin {args.kotlin} resolved live annotation defaults from sibling and nested classpath roots")
