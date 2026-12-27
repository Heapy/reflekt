"""Read the actual Maven snapshot selected by metadata. Compare unmodified payload bytes."""
from difflib import unified_diff
from hashlib import sha256
import json
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile, is_zipfile

from . import GROUP, LIBRARIES, VERSION, require

JVM = {f"reflekt-{name}" for name in LIBRARIES}
MARKERS = {name + ".gradle.plugin": name for name in (GROUP, GROUP + ".portable")}
PLUGIN = "reflekt-gradle-plugin"
COMPILER = "reflekt-compiler"
PORTABLE = "reflekt-portable"
RUNTIME_EDGES = {
    "reflekt-core": set(), "reflekt-runtime": {"reflekt-core"}, "reflekt-lite": {"reflekt-runtime"},
    "reflekt-dsl": {"reflekt-runtime"}, "reflekt-fallback": {"reflekt-core"},
}
SOURCES = {"reflekt-core": "Index.kt", "reflekt-runtime": "CallableAdapters.kt", "reflekt-dsl": "Reflekt.kt",
           "reflekt-lite": "Lite.kt", "reflekt-fallback": "FullFallback.kt", PLUGIN: "ReflektPlugin.kt"}


def digest(file):
    return sha256(file.read_bytes()).hexdigest()


def snapshot(repo, portable):
    selected = {}
    for meta in sorted(repo.glob(f"**/{VERSION}/maven-metadata.xml")):
        document = ElementTree.parse(meta)
        name = document.findtext("artifactId")
        if not portable and name.startswith(PORTABLE):
            continue
        group = MARKERS.get(name, GROUP)
        expected = repo / group.replace(".", "/") / name / VERSION
        require(document.findtext("groupId") == group and meta.parent == expected and
                document.findtext("version") == VERSION, f"Invalid Maven coordinates in {meta}")
        require(name not in selected, f"Duplicate module {name}")
        artifacts = selected[name] = {}
        for record in document.findall("versioning/snapshotVersions/snapshotVersion"):
            suffix = ("-" + record.findtext("classifier") if record.findtext("classifier") else "") + "." + record.findtext("extension")
            path = meta.parent / (name + "-" + record.findtext("value") + suffix)
            require(path.is_file() and suffix not in artifacts, f"Missing or ambiguous snapshot {path}")
            require(digest(path) == Path(str(path) + ".sha256").read_text().strip(), f"Checksum mismatch for {path}")
            artifacts[suffix] = path
    required = JVM | set(MARKERS) | {COMPILER, PLUGIN}
    if portable:
        variants = ("jvm", "js", "wasm-js", "linuxx64", "macosarm64", "iosarm64", "iossimulatorarm64")
        required |= {PORTABLE, *(f"{PORTABLE}-{p}" for p in variants)}
    require(required <= selected.keys(), f"Missing publications {required - selected.keys()}")
    require(any(module.startswith(COMPILER + "-k") for module in selected), "No DevKit compiler binary")
    return selected


def pom(module, files):
    root = ElementTree.parse(files[".pom"]).getroot()
    key = lambda tag: root.findtext("{*}" + tag)
    expected = MARKERS.get(module, GROUP), module, VERSION
    require((key("groupId"), key("artifactId"), key("version")) == expected, f"POM coordinates for {module}")
    for tag in ("name", "description", "url", "licenses/{*}license/{*}url", "developers/{*}developer/{*}id", "scm/{*}url"):
        require(key(tag), f"{module} missing POM {tag}")
    dependencies = {}
    for dep in root.findall("{*}dependencies/{*}dependency"):
        group, name, version = (dep.findtext("{*}" + k) for k in ("groupId", "artifactId", "version"))
        require(group and name and version and "+" not in version, f"Unpinned dependency in {module}")
        require(group != GROUP or version == VERSION, f"Wrong {module} -> {name} version")
        dependencies[(group, name)] = version, dep.findtext("{*}scope", "compile")
    if module in MARKERS:
        require(key("packaging") == "pom" and set(files) == {".pom"} and
                dependencies == {(GROUP, PLUGIN): (VERSION, "compile")}, f"Invalid Gradle marker {module}")
    if module in JVM:
        require({name for group, name in dependencies if group == GROUP} == RUNTIME_EDGES[module],
                f"Wrong POM edges for {module}: {dependencies}")
        require(("org.jetbrains.kotlin", "kotlin-reflect") not in dependencies, f"{module} leaked Full")
        lite = ("org.jetbrains.kotlinx", "kotlinx.reflect.lite")
        require((lite in dependencies) == (module == "reflekt-lite"), f"Wrong Lite dependency for {module}")
    return dependencies


def metadata(module, files, selected, dependencies):
    model = json.loads(files[".module"].read_bytes())

    def coordinate(target):
        name = target["module"]
        require(target["group"] == GROUP and target["version"] == VERSION and name in selected,
                f"Unresolvable metadata link in {module}: {target}")
        if "url" in target:
            require(target["url"] == f"../../{name}/{VERSION}/{name}-{VERSION}.module", f"Broken redirect in {module}")
        return name

    owner = coordinate(model["component"])
    require(owner == module or module.startswith(owner + "-"), f"Wrong parent of {module}: {owner}")
    variants = model["variants"]
    require(variants and len(variants) == len({v["name"] for v in variants}), f"Invalid variants of {module}")
    seen = set()
    for variant in variants:
        if "available-at" in variant:
            coordinate(variant["available-at"])
            continue
        for item in variant.get("files", []):
            suffix = item["url"].removeprefix(module + "-" + VERSION)
            path = files.get(suffix)
            require(path and item["size"] == path.stat().st_size and item["sha256"] == digest(path),
                    f"Metadata file mismatch {module}: {item['url']}")
            seen.add(suffix)
        if module in JVM or module == PLUGIN:
            scope = {"apiElements": {"compile"}, "runtimeElements": {"compile", "runtime"}}.get(variant["name"])
            if scope:
                actual = {(dep["group"], dep["module"]): dep["version"]["requires"] for dep in variant.get("dependencies", [])}
                expected = {key: ver for key, (ver, kind) in dependencies.items() if kind in scope}
                require(expected == actual, f"{module} {variant['name']} differs from POM: {actual} vs {expected}")
    if module in (COMPILER, PORTABLE):
        tooling = "-kotlin-tooling-metadata.json"
        project = json.loads(files[tooling].read_bytes())
        require(project["buildSystem"] == "Gradle" and project["projectTargets"], f"Missing Kotlin targets in {module}")
        seen.add(tooling)
    require(set(files) - {".pom", ".module", "-javadoc.jar"} <= seen, f"Missing metadata files for {module}")
    if module in JVM or module == PLUGIN:
        require({"apiElements", "runtimeElements", "sourcesElements"} <= {v["name"] for v in variants},
                f"Missing JVM variant of {module}")


def archive(module, files, api):
    with ZipFile(files["-sources.jar"]) as sources:
        names = {Path(key).name for key in sources.namelist() if key.endswith(".kt")}
        entry = SOURCES.get(module, "Registrar.kt" if module.startswith(COMPILER) else "Catalog.kt")
        require(entry in names, f"{module} missing {entry} in sources")
    if (api and module in JVM | {PLUGIN, COMPILER}) or "-javadoc.jar" in files:
        require("-javadoc.jar" in files, f"{module} missing Javadoc classifier")
        with ZipFile(files["-javadoc.jar"]) as docs:
            require("index.html" in docs.namelist() and len(docs.read("index.html")) > 100, f"{module} empty documentation")
    if ".klib" in files:
        with ZipFile(files[".klib"]) as lib:
            require(b"compiler_version=" in lib.read("default/manifest") and any(
                n.startswith("default/ir/") for n in lib.namelist()), f"Incomplete KLIB for {module}")
            strings = lib.read("default/ir/strings.knt")
            require(b"src/commonMain/kotlin/Catalog.kt" in strings and b"/catalog/src/commonMain" not in strings,
                    f"Unexpected source path in {module}")
        return
    with ZipFile(files[".jar"]) as jar:
        names = jar.namelist()
        require(len(names) == len(set(names)) and not jar.testzip(), f"Malformed JAR for {module}")
        require(not any(name.endswith((".java", ".kt")) or name.startswith("/") or ".." in name.split("/")
                        for name in names), f"Invalid payload in {module}")
        if module in (COMPILER, PORTABLE):
            require("META-INF/kotlin-project-structure-metadata.json" in names, f"Missing MPP structure for {module}")
            return
        classes = {name for name in names if name.endswith(".class")}
        require(any(name.startswith("io/heapy/reflekt/") for name in classes), f"{module} missing JVM code")
        if module in JVM | {PLUGIN, PORTABLE + "-jvm"}:
            require(all(name.startswith("io/heapy/reflekt/") for name in classes), f"Unexpected embedded code in {module}")
        if module == PLUGIN:
            for marker, kind in ((GROUP, "ReflektPlugin"), (GROUP + ".portable", "PortablePlugin")):
                descriptor = jar.read(f"META-INF/gradle-plugins/{marker}.properties").decode().splitlines()
                implementations = [line.partition("=")[2] for line in descriptor if line.startswith("implementation-class=")]
                require(implementations == [f"{GROUP}.{kind}"] and f"io/heapy/reflekt/{kind}.class" in classes,
                        f"Broken plugin descriptor {marker}")
        services = {name for name in names if name.startswith("META-INF/services/")}
        expected = set()
        if module == "reflekt-fallback":
            expected.add(GROUP + ".platform.PlatformFallback")
        if module.startswith(COMPILER + "-"):
            expected = {"org.jetbrains.kotlin.compiler.plugin." + kind for kind in ("CommandLineProcessor", "CompilerPluginRegistrar")}
        paths = {"META-INF/services/" + service for service in expected}
        require(services == (paths | {"META-INF/services/"} if paths else set()), f"Unexpected SPI in {module}: {services}")
        for path in paths:
            names = jar.read(path).decode().splitlines()
            require(len(names) == 1 and names[0].replace(".", "/") + ".class" in classes, f"Broken SPI {module} {path}")


def inspect(repo, portable=True, api=True):
    selected = snapshot(repo, portable)
    for module, files in selected.items():
        deps = pom(module, files)
        if module not in MARKERS:
            metadata(module, files, selected, deps)
            archive(module, files, api)
    return {module + suffix: path for module, files in selected.items() for suffix, path in files.items()}


def difference(left, right):
    if is_zipfile(left) and is_zipfile(right):
        with ZipFile(left) as first, ZipFile(right) as second:
            def details(archive, name):
                if name not in archive.NameToInfo:
                    return None
                info = archive.getinfo(name)
                return (sha256(archive.read(name)).hexdigest(), info.date_time, info.external_attr, info.compress_type)
            changes = {}
            for name in sorted(set(first.namelist()) | set(second.namelist())):
                a, b = details(first, name), details(second, name)
                if a != b:
                    changes[name] = [a, b]
            return changes or "ZIP ordering or container metadata differs"
    return list(unified_diff(left.read_text().splitlines(), right.read_text().splitlines()))


def compare(first, second, output):
    mismatches = {}
    manifest = {}
    for key in sorted(first.keys() | second.keys()):
        if key not in first or key not in second:
            mismatches[key] = "Missing artifact"
            continue
        a, b = first[key], second[key]
        manifest[key] = [digest(a), digest(b)]
        if manifest[key][0] != manifest[key][1]:
            mismatches[key] = difference(a, b)
    output.write_text(json.dumps({"sha256": manifest, "differences": mismatches}, indent=2, sort_keys=True) + "\n")
    require(not mismatches, f"Different outputs {list(mismatches)}, see {output}")
