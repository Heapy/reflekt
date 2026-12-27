"""Build the ClassValue-only comparison without modifying any checkout or published dependency."""
from difflib import unified_diff
from io import BytesIO
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
from zipfile import ZipFile

from benchmark_inputs import ROOT

INDEX = "core/src/main/kotlin/io/heapy/reflekt/index/Index.kt"


def classvalue_source(text):
    local = "private val local = AtomicReferenceArray<Any?>(128)"
    conversion = "    val source = (type as? ClassBasedDeclarationContainer)?.jClass ?: return lookup.entry(type)\n"
    prefix, declaration, remainder = text.partition(conversion)
    cache, end, suffix = remainder.partition("    return entry\n}")
    if (prefix.count(local) != 1 or not declaration or not end or
            "val slot = source.hashCode() and (local.length() - 1)" not in cache or
            cache.count("InstalledClasses.find(source)") != 3):
        raise ValueError("Review the indexedEntry implementation before comparing its local cache")
    # Keep line tables stable, including the class that implements InstalledClasses.
    return (prefix.replace(local, "") + declaration + "    return InstalledClasses.find(source)\n" +
            "\n" * cache.count("\n") + "}" + suffix)


def verify_variant(after, variant):
    with ZipFile(after) as original, ZipFile(variant) as changed:
        names = set(original.namelist())
        if names != set(changed.namelist()) or len(names) != len(original.filelist) or len(names) != len(changed.filelist):
            raise ValueError("ClassValue variant changed the archive layout")
        differences = {name for name in names if original.read(name) != changed.read(name)}
        if differences != {"io/heapy/reflekt/index/IndexKt.class"}:
            raise ValueError(f"Expected a change to IndexKt only, got {sorted(differences)}")


def verify_strategy(classpath, folder, *, local):
    code = subprocess.check_output(["javap", "-c", "-p", "-classpath", classpath,
                                    "io.heapy.reflekt.runtime.ClassOperationsKt", "io.heapy.reflekt.index.IndexKt",
                                    "io.heapy.reflekt.index.ClassCache", "io.heapy.reflekt.index.ClassCache$Values"],
                                   text=True)
    (folder / "lookup-strategy.txt").write_text(code)
    lookup = code.partition(" indexedMemberTarget(")[2].partition("\n\n")[0]
    entry = code.partition(" indexedEntry(")[2].partition("\n\n")[0]
    if ("IndexKt.indexedEntry:" not in lookup or "Lookup.entry:" not in entry or
            entry.count("InstalledClasses.find:") != (3 if local else 1) or
            any((marker in entry) != local for marker in ("AtomicReferenceArray", "Class.hashCode:")) or
            "ClassCache$Values.get:" not in code or "ClassCache$Values extends java.lang.ClassValue" not in code):
        raise ValueError(f"Unverified member lookup strategy, expected local={local}")


def build_classvalue(output, root=ROOT):
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="classvalue-", dir=root / "build") as directory:
        project = Path(directory)
        tree = subprocess.check_output(["git", "archive", "HEAD"], cwd=root)
        with tarfile.open(fileobj=BytesIO(tree)) as archive:
            archive.extractall(project, filter="data")
        file = project / INDEX
        source = file.read_text()
        variant = classvalue_source(source)
        file.write_text(variant)
        diff = unified_diff(source.splitlines(True), variant.splitlines(True), "a/" + INDEX, "b/" + INDEX)
        (output / "classvalue.diff").write_text("".join(diff))
        subprocess.run([root / "gradlew", "--offline", "--max-workers=2", "--console=plain",
                        "-p", project, ":reflekt-core:jar"], check=True)
        jar, = (project / "core/build/libs").glob("reflekt-core-*.jar")
        return Path(shutil.copyfile(jar, output / jar.name))
