"""Read the actual Maven snapshot selected by metadata. Compare unmodified payload bytes."""
from difflib import unified_diff
from hashlib import sha256
import json
from pathlib import Path
import re
from xml.etree import ElementTree
from zipfile import ZipFile, is_zipfile

from . import GROUP, KOTLIN, LIBRARIES, LITE, ROOT, VERSION, require

JVM = {f"reflekt-{name}" for name in LIBRARIES}
MARKERS = {name + ".gradle.plugin": name for name in (GROUP, GROUP + ".portable")}
PLUGIN = "reflekt-gradle-plugin"
COMPILER = "reflekt-compiler"
PORTABLE = "reflekt-portable"
PORTABLE_TARGETS = {
    PORTABLE: ("common", None),
    f"{PORTABLE}-jvm": ("jvm", None),
    f"{PORTABLE}-js": ("js", None),
    f"{PORTABLE}-wasm-js": ("wasm", "js"),
    **{f"{PORTABLE}-{target.replace('_', '')}": ("native", target)
       for target in ("linux_x64", "macos_arm64", "ios_arm64", "ios_simulator_arm64")},
}
KLIBS = PORTABLE_TARGETS.keys() - {PORTABLE, f"{PORTABLE}-jvm"}
RUNTIME_EDGES = {
    "reflekt-core": set(), "reflekt-runtime": {"reflekt-core"}, "reflekt-lite": {"reflekt-runtime"},
    "reflekt-dsl": {"reflekt-runtime"}, "reflekt-fallback": {"reflekt-core"},
}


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
        required.update(PORTABLE_TARGETS)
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
        require((group, name) not in dependencies, f"Duplicate POM dependency in {module}: {name}")
        dependencies[(group, name)] = version, dep.findtext("{*}scope", "compile")
    if module in MARKERS:
        require(key("packaging") == "pom" and set(files) == {".pom"} and
                dependencies == {(GROUP, PLUGIN): (VERSION, "compile")}, f"Invalid Gradle marker {module}")
    if module in JVM:
        expected = {(GROUP, name): (VERSION, "compile") for name in RUNTIME_EDGES[module]}
        expected[("org.jetbrains.kotlin", "kotlin-stdlib")] = (KOTLIN[0], "compile")
        if module == "reflekt-lite":
            expected[("org.jetbrains.kotlinx", "kotlinx.reflect.lite")] = (LITE, "compile")
            expected[("org.jetbrains.kotlin", "kotlin-metadata-jvm")] = (KOTLIN[0], "runtime")
        require(dependencies == expected, f"Wrong POM edges for {module}: {dependencies} vs {expected}")
    return dependencies


def portable_variant(module, variant, payload):
    attributes = variant["attributes"]
    platform, target = PORTABLE_TARGETS[module]
    require(attributes.get("org.jetbrains.kotlin.platform.type") == platform and
            (target is None or attributes.get(f"org.jetbrains.kotlin.{platform}.target") == target),
            f"Wrong portable target for {module} {variant['name']}: {attributes}")
    if attributes.get("org.gradle.category") == "documentation" and attributes.get("org.gradle.docstype") == "sources":
        suffix = "-sources.jar"
    elif platform == "native" and attributes.get("org.gradle.usage") == "kotlin-metadata":
        suffix = "-metadata.jar"
    else:
        suffix = ".klib" if module in KLIBS else ".jar"
    require(payload == [suffix], f"Wrong {module} {variant['name']} payload: {payload}")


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
    parent = next((name for name in (COMPILER, PORTABLE) if module.startswith(name + "-")), module)
    require(owner == parent and ("url" in model["component"]) == (module != parent),
            f"Wrong parent of {module}: {owner}")
    variants = model["variants"]
    require(variants and len(variants) == len({v["name"] for v in variants}), f"Invalid variants of {module}")
    redirects = {}
    seen = set()
    for variant in variants:
        if "available-at" in variant:
            link = variant["available-at"]
            target = coordinate(link)
            require(module in (COMPILER, PORTABLE) and target.startswith(module + "-") and "url" in link
                    and not variant.get("files"), f"Invalid redirect in {module}: {link}")
            redirects[variant["name"]] = (target, variant["attributes"])
            continue
        payload = []
        for item in variant.get("files", []):
            prefix = module + "-" + VERSION
            require(item["url"].startswith(prefix), f"Invalid file URL in {module}: {item['url']}")
            suffix = item["url"].removeprefix(prefix)
            path = files.get(suffix)
            require(path and item["size"] == path.stat().st_size and item["sha256"] == digest(path),
                    f"Metadata file mismatch {module}: {item['url']}")
            seen.add(suffix)
            payload.append(suffix)
        if module in PORTABLE_TARGETS:
            portable_variant(module, variant, payload)
        if module in JVM or module == PLUGIN:
            suffix = {"apiElements": ".jar", "runtimeElements": ".jar", "sourcesElements": "-sources.jar",
                      "javadocElements": "-javadoc.jar"}.get(variant["name"])
            if suffix:
                require(payload == [suffix], f"Wrong {module} {variant['name']} payload: {payload}")
            scope = {"apiElements": {"compile"}, "runtimeElements": {"compile", "runtime"}}.get(variant["name"])
            if scope:
                declared = variant.get("dependencies", [])
                constraints = variant.get("dependencyConstraints", [])
                actual = {(dep["group"], dep["module"]): dep["version"] for dep in declared}
                expected = {key: {"requires": ver} for key, (ver, kind) in dependencies.items() if kind in scope}
                # Gradle resolves all entries. A duplicate or a stricter constraint can select a newer library.
                require(len(declared) == len(actual) and not constraints and expected == actual,
                        f"{module} {variant['name']} differs from POM: {declared}, {constraints} vs {expected}")
    if module in (COMPILER, PORTABLE):
        children = {variant["name"]: (name, variant["attributes"])
                    for name, child in selected.items() if name.startswith(module + "-")
                    for variant in json.loads(child[".module"].read_bytes())["variants"]}
        require(redirects == children, f"Broken variant redirects in {module}: {redirects.keys()} vs {children.keys()}")
        tooling = "-kotlin-tooling-metadata.json"
        project = json.loads(files[tooling].read_bytes())
        require(project["buildSystem"] == "Gradle" and project["projectTargets"], f"Missing Kotlin targets in {module}")
        seen.add(tooling)
    require(set(files) - {".pom", ".module", "-javadoc.jar"} <= seen, f"Missing metadata files for {module}")
    if module in JVM or module == PLUGIN:
        require({"apiElements", "runtimeElements", "sourcesElements"} <= {v["name"] for v in variants},
                f"Missing JVM variant of {module}")


def source_inputs(module, project=ROOT):
    compiler = project / "compiler"
    if module == COMPILER or module.startswith(COMPILER + "-"):
        roots = [("commonMain/", root) for root in
                 (project / "shared", compiler / "shared", compiler / "src/commonMain/kotlin")]
        if module != COMPILER:
            for version in KOTLIN:
                main = "k" + version.replace(".", "") + "Main"
                roots.append((main + "/", compiler / "src" / main / "kotlin"))
    elif module in JVM or module == PLUGIN:
        base = project / module.removeprefix("reflekt-")
        roots = [("", base / "src/main" / language) for language in ("java", "kotlin")]
        if module == "reflekt-core":
            roots.append(("", project / "shared"))
        if module == PLUGIN:
            roots.extend(("", root) for root in (project / "shared/io/heapy/reflekt/contract",
                         compiler / "shared", base / "build/generated/sources/buildConfig/main"))
    else:
        require(module in PORTABLE_TARGETS, f"Unexpected publication {module}")
        catalog = project / "portable/catalog/src"
        roots = [("commonMain/", catalog / "commonMain/kotlin")]
        if module == PORTABLE + "-jvm":
            roots.append(("jvmMain/", catalog / "jvmMain/kotlin"))
    for prefix, root in roots:
        for path in root.rglob("*"):
            if path.suffix in (".kt", ".java"):
                yield prefix + path.relative_to(root).as_posix(), path


def verify_sources(module, file, project=ROOT):
    with ZipFile(file) as sources:
        names = sources.namelist()
        require(len(names) == len(set(names)) and not sources.testzip(), f"Malformed source JAR for {module}")
        actual = {name for name in names if name.endswith((".kt", ".java"))}
        expected = set()
        for name, path in source_inputs(module, project):
            require(name not in expected, f"Duplicate source path in {module}: {name}")
            require(name in actual and sources.read(name) == path.read_bytes(),
                    f"Missing or stale source in {module}: {name}")
            expected.add(name)
        require(expected and actual == expected, f"Unexpected sources in {module}: {sorted(actual - expected)}")


def klib_compiler(module, path, kotlin):
    with ZipFile(path) as lib:
        names = lib.namelist()
        require(len(names) == len(set(names)) and not lib.testzip(), f"Malformed KLIB for {module}")
        required = ("manifest", "ir/strings.knt", "ir/bodies.knb", "ir/irDeclarations.knd", "linkdata/module")
        require(all("default/" + name in names and lib.getinfo("default/" + name).file_size for name in required),
                f"Incomplete KLIB for {module}")
        manifest = lib.read("default/manifest").decode().splitlines()
        compilers = [line for line in manifest if re.match(r"\s*compiler_version(?:[\s:=]|$)", line)]
        require(kotlin in KOTLIN and compilers == [f"compiler_version={kotlin}"],
                f"{module} compiler_version must be {kotlin}, found {compilers}")
        # A cross-published KLIB can have correct checksums and still fail target resolution.
        target = sorted(line for line in manifest
                        if re.match(r"\s*(?:builtins_platform|native_targets|wasm_targets)(?:[\s:=]|$)", line))
        platform, detail = PORTABLE_TARGETS[module]
        expected = [f"builtins_platform={platform.upper()}"]
        if platform == "native":
            expected.append(f"native_targets={detail}")
        elif platform == "wasm":
            expected.append(f"wasm_targets=wasm-{detail}")
        require(target == expected, f"Wrong KLIB target for {module}: {target} vs {expected}")
        strings = lib.read("default/ir/strings.knt")
        require(b"src/commonMain/kotlin/Catalog.kt" in strings and b"/catalog/src/commonMain" not in strings,
                f"Unexpected source path in {module}")
    return compilers[0].removeprefix("compiler_version=")


def archive(module, files, api, *, kotlin=None, project=ROOT):
    verify_sources(module, files["-sources.jar"], project)
    if (api and module in JVM | {PLUGIN, COMPILER}) or "-javadoc.jar" in files:
        require("-javadoc.jar" in files, f"{module} missing Javadoc classifier")
        with ZipFile(files["-javadoc.jar"]) as docs:
            require("index.html" in docs.namelist() and len(docs.read("index.html")) > 100, f"{module} empty documentation")
            if module in JVM | {PLUGIN}:
                require(any(key.startswith(module + "/io.heapy.reflekt") and key.endswith("/index.html")
                            for key in docs.namelist()), f"Missing Dokka package pages for {module}")
    if module in KLIBS or ".klib" in files:
        require(module in KLIBS and ".klib" in files, f"Missing KLIB for {module}")
        return klib_compiler(module, files[".klib"], kotlin)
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
        expected = {}
        if module == "reflekt-fallback":
            expected[GROUP + ".platform.PlatformFallback"] = GROUP + ".fallback.FullFallback"
        if module.startswith(COMPILER + "-"):
            expected = {"org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor": GROUP + ".DevKitProcessor",
                        "org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar": GROUP + ".DevKitRegistrar"}
            targets = jar.read(f"META-INF/kotlin/plugin/{GROUP}/versions.txt").decode().splitlines()
            require(targets == list(KOTLIN), f"Unexpected DevKit targets: {targets}")
            for kotlin in KOTLIN:
                root = f"META-INF/kotlin/plugin/{GROUP}/versions/{kotlin}/io/heapy/reflekt/plugin/"
                for kind in ("Options", "Registrar"):
                    require(root + kind + ".class" in classes, f"Missing {kind} for Kotlin {kotlin} in {module}")
        paths = {"META-INF/services/" + service: impl for service, impl in expected.items()}
        require(services == (set(paths) | {"META-INF/services/"} if paths else set()), f"Unexpected SPI in {module}: {services}")
        for path, impl in paths.items():
            require(jar.read(path).decode().splitlines() == [impl] and impl.replace(".", "/") + ".class" in classes,
                    f"Broken SPI {module} {path}")


def inspect(repo, portable=True, api=True, *, kotlin, project=ROOT):
    selected = snapshot(repo, portable)
    compilers = {}
    for module, files in selected.items():
        deps = pom(module, files)
        if module not in MARKERS:
            metadata(module, files, selected, deps)
            compiler = archive(module, files, api, kotlin=kotlin, project=project)
            if compiler is not None:
                compilers[module] = compiler
    artifacts = {module + suffix: path for module, files in selected.items() for suffix, path in files.items()}
    return artifacts, compilers


def compiler_guides(artifacts, site):
    """Both the root and the DevKit binary ship the compiler guide as Javadoc."""
    pages = ("operations.html", "measurements.json", "migration.html", "performance.html",
             *(f"operations-{kotlin}.tsv" for kotlin in KOTLIN))
    for key in artifacts:
        if key.startswith(COMPILER) and key.endswith(".pom"):
            classifier = key.removesuffix(".pom") + "-javadoc.jar"
            require(classifier in artifacts, f"Missing {classifier}")
            with ZipFile(artifacts[classifier]) as docs:
                require(b"<!-- published-api -->" not in docs.read("index.html"), f"Unrendered index in {classifier}")
                for page in pages:
                    require(page in docs.NameToInfo and docs.read(page) == (site / page).read_bytes(),
                            f"Missing or stale {page} in {classifier}")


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
