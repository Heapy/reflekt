"""Exercise both sides of source-index, row, payload and directory partition limits."""
from collections import Counter
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from classfiles import ROOT, TOOLS, Report, generated, inspect, settings


def long_names(package, target):
    base, extra = divmod(target - 95, 96)  # 96 names, joined with 95 newlines.
    return [f"Entry{i}_".ljust(base + int(i < extra) - len(package) - 1, "x") for i in range(96)]


def write_sources(project: Path):
    settings(project, "boundaries")
    module = project / "boundaries"
    main = module / "src/main/kotlin"
    test = module / "src/test/java"
    main.mkdir(parents=True)
    test.mkdir(parents=True)
    shutil.copyfile(TOOLS / "tests/boundaries.gradle.kts", module / "build.gradle.kts")
    shutil.copyfile(TOOLS / "tests/DirectoryChecks.java", test / "DirectoryChecks.java")
    checks = []

    def fixture(group, code):
        (main / f"{group}.kt").write_text(f"package limits.{group}\n{code}\n")

    for n in (95, 96, 97):
        fixture(f"c{n}", "\n".join(f"class C{i}" for i in range(n)))
        fixture(f"f{n}", "\n".join(f"fun f{i}() = {i}" for i in range(n)))
        fixture(f"p{n}", "\n".join(f"val p{i} = {i}" for i in range(n)))
        fixture(f"mixed{n}", "\n".join(f"class C{i}" if i < 32 else f"val p{i} = {i}" if i < 64
                                       else f"fun f{i}() = {i}" for i in range(n)))
        checks.append(f'check(names.count {{ it.startsWith("limits.c{n}.") }} == {n})')
    for n in (20999, 21000, 21001):
        package = f"limits.n{n}"
        names = long_names(package, n)
        fixture(f"n{n}", "\n".join(f"class {name}" for name in names))
        checks.append(f'check(names.count {{ it.startsWith("{package}.") }} == 96)')
        checks.append(f'check(Reflekt.findClass("{package}.{names[-1]}") != null)')

    for n in (47, 48, 49):
        rows = "\n".join(f"    val p{i}: Int get() = {i}" for i in range(n))
        fixture(f"rows{n}", "class Owner {\n" + rows + "\n}")
        checks.append(f"check(limits.rows{n}.Owner::class.memberProperties.size == {n})")
    for n in (1023, 1024, 1025):
        values = ", ".join(map(str, range(n)))
        fixture(f"payload{n}", f"@limits.Marker({values}) class Owner")
        checks.append(f"check(limits.payload{n}.Owner::class.findAnnotation<Marker>()!!.ids.contentEquals(IntArray({n}) {{ it }}))")
        # Two getters each cost a receiver and result token. The annotation and vararg add two more.
        slots = ", ".join(map(str, range(n - 6)))
        fixture(f"cost{n}", f"""class Owner {{
    @limits.Marker({slots}) val first: Int get() = 1
    val second: Int get() = 2
}}""")
        checks.append(f"""check(limits.cost{n}.Owner::class.memberProperties.single {{ it.name == "first" }}
        .findAnnotation<Marker>()!!.ids.contentEquals(IntArray({n - 6}) {{ it }}))""")

    fixture("bulk", "\n".join(f"class Entry{i}" for i in range(1023)))
    for i in range(257):
        (main / f"Unit{i}.kt").write_text(f"package limits.one\nclass Unit{i}\n")
    (main / "Main.kt").write_text("""package limits

import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.*

@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY)
annotation class Marker(vararg val ids: Int)

fun main() {
    val names = Reflekt.types().mapNotNull { it.qualifiedName }.toSet()
    check(names.count { it.startsWith("limits.bulk.") } == 1023)
    check(names.count { it.startsWith("limits.one.") } == 257)
    """ + "\n    ".join(checks) + '\n    println("Verified partition contents")\n}\n')
    return module


def validate(report: Report):
    providers = {owner for owner, *_ in report.entries("CLASS")
                 if owner.startswith("limits/") and generated(owner) and "$" not in owner}
    groups = Counter(owner.split("/")[1] for owner in providers)
    helpers = Counter((owner.split("/")[1], match[1]) for owner, name, *_ in report.entries("METHOD")
                      if owner in providers and (match := re.search(r"\$(properties|payloadPart)\d+$", name)))
    for group, middle, layout in (
            ("c", 96, (1, 1, 2)), ("p", 96, (1, 1, 2)), ("f", 96, (1, 1, 2)),
            ("mixed", 96, (1, 1, 3)), ("n", 21000, (1, 1, 2)),
            ("rows", 48, (0, 0, 2)), ("cost", 1024, (1, 1, 2)), ("payload", 1024, (1, 1, 2))):
        for size, expected in zip(range(middle - 1, middle + 2), layout):
            package = f"{group}{size}"
            actual = groups[package]
            if group in ("rows", "cost", "payload"):
                if actual != 1:
                    raise ValueError(f"{package}: expected one provider, got {actual}")
                key = "payloadPart" if group == "payload" else "properties"
                actual = helpers[package, key]
            if actual != expected:
                raise ValueError(f"{package}: expected {expected} parts, got {actual}")


def run(version):
    with tempfile.TemporaryDirectory(prefix="partitions-", dir=ROOT / "build") as directory:
        project = Path(directory)
        module = write_sources(project)
        subprocess.run([ROOT / "gradlew", "-p", project, "--console=plain", "--no-build-cache",
                        f"-Pcompiler={version}", ":boundaries:jar", ":boundaries:run",
                        ":boundaries:checkDirectories"], check=True)
        report = inspect("limits", module / "build/libs/boundaries.jar")
        validate(report)
        print(f"Partitions {version}: {report.summary()} {report.limits()}", flush=True)
