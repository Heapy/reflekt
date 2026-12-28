"""Small publication mutations with valid coordinates and matching payload digests."""
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from . import GROUP, KOTLIN, LITE, ROOT, VERSION
from .artifacts import COMPILER, archive, digest, metadata, pom, source_inputs


class PublicationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_adapter_compile_scope_and_reader_are_part_of_the_pom(self):
        file = self.root / "artifact.pom"

        def inspect(scope="compile", reader=True):
            edges = [(GROUP, "reflekt-runtime", VERSION, scope),
                     ("org.jetbrains.kotlin", "kotlin-stdlib", KOTLIN[0], "compile"),
                     ("org.jetbrains.kotlinx", "kotlinx.reflect.lite", LITE, "compile")]
            if reader:
                edges.append(("org.jetbrains.kotlin", "kotlin-metadata-jvm", KOTLIN[0], "runtime"))
            deps = "".join(f"<dependency><groupId>{g}</groupId><artifactId>{n}</artifactId>"
                           f"<version>{v}</version><scope>{s}</scope></dependency>" for g, n, v, s in edges)
            file.write_text(f"""<project><groupId>{GROUP}</groupId><artifactId>reflekt-lite</artifactId>
                <version>{VERSION}</version><name>Lite</name><description>Lite</description><url>docs</url>
                <licenses><license><url>license</url></license></licenses><scm><url>git</url></scm>
                <developers><developer><id>Heapy</id></developer></developers>
                <dependencies>{deps}</dependencies></project>""")
            pom("reflekt-lite", {".pom": file})

        inspect()
        with self.assertRaisesRegex(AssertionError, "POM"):
            inspect("runtime")
        with self.assertRaisesRegex(AssertionError, "POM"):
            inspect(reader=False)

    def test_api_cannot_point_to_sources_even_with_their_correct_hash(self):
        name = "reflekt-core"
        binary = self.root / "binary"
        binary.write_bytes(b"compiled")
        sources = self.root / "source"
        sources.write_bytes(b"source")
        files = {".jar": binary, "-sources.jar": sources, ".module": self.root / "module"}

        def variant(kind, suffix):
            path = files[suffix]
            return {"name": kind + "Elements", "files": [{"url": f"{name}-{VERSION}{suffix}",
                    "size": path.stat().st_size, "sha256": digest(path)}]}

        def inspect(api):
            model = {"component": {"group": GROUP, "module": name, "version": VERSION}, "variants": [
                variant("api", api), variant("runtime", ".jar"), variant("sources", "-sources.jar")]}
            files[".module"].write_text(json.dumps(model))
            metadata(name, files, {name: files}, {})

        inspect(".jar")
        with self.assertRaisesRegex(AssertionError, "apiElements"):
            inspect("-sources.jar")

    def test_native_variants_must_match_their_target_and_archive(self):
        module = "reflekt-portable-iosarm64"
        parent = "reflekt-portable"
        owner = {"group": GROUP, "module": parent, "version": VERSION,
                 "url": f"../../{parent}/{VERSION}/{parent}-{VERSION}.module"}
        files = {".module": self.root / "module"}
        for suffix in (".klib", "-sources.jar", "-metadata.jar"):
            files[suffix] = self.root / ("fixture" + suffix)
            files[suffix].write_text(suffix)

        def variant(name, usage, suffix, target):
            file = files[suffix]
            attrs = {"org.jetbrains.kotlin.platform.type": "native", "org.jetbrains.kotlin.native.target": target,
                     "org.gradle.usage": usage, "org.gradle.category": "library"}
            if name == "Sources":
                attrs.update({"org.gradle.category": "documentation", "org.gradle.docstype": "sources"})
            return {"name": f"iosArm64{name}Elements-published", "attributes": attrs, "files": [
                {"url": f"{module}-{VERSION}{suffix}", "size": file.stat().st_size, "sha256": digest(file)}]}

        def verify(target="ios_arm64", api=".klib"):
            entries = [variant("Api", "kotlin-api", ".klib", target),
                       variant("Sources", "kotlin-runtime", "-sources.jar", target),
                       variant("Metadata", "kotlin-metadata", "-metadata.jar", target)]
            if api != ".klib":
                other = entries[1 if api == "-sources.jar" else 2]
                entries[0]["files"], other["files"] = other["files"], entries[0]["files"]
            files[".module"].write_text(json.dumps({"component": owner, "variants": entries}))
            metadata(module, files, {parent: {}, module: files}, {})

        verify()
        for target in ("linux_x64", "ios_simulator_arm64", "iosarm64"):
            with self.subTest(target=target), self.assertRaisesRegex(AssertionError, "target"):
                verify(target)
        for api in ("-sources.jar", "-metadata.jar"):
            with self.subTest(api=api), self.assertRaisesRegex(AssertionError, "payload"):
                verify(api=api)

    def test_duplicate_or_stronger_runtime_dependency_cannot_override_the_pom(self):
        module = "reflekt-core"
        binary = self.root / "core.jar"
        binary.write_bytes(b"compiled")
        sources = self.root / "sources.jar"
        sources.write_bytes(b"sources")
        model = self.root / "model"
        files = {".jar": binary, "-sources.jar": sources, ".module": model}
        key = ("org.jetbrains.kotlin", "kotlin-stdlib")
        kotlin = {"group": key[0], "module": key[1], "version": {"requires": KOTLIN[0]}}
        newer = {**kotlin, "version": {"requires": KOTLIN[1]}}

        def verify(runtime):
            variants = []
            for name in ("apiElements", "runtimeElements", "sourcesElements"):
                suffix = "-sources.jar" if name == "sourcesElements" else ".jar"
                path = files[suffix]
                item = {"url": f"{module}-{VERSION}{suffix}", "size": path.stat().st_size, "sha256": digest(path)}
                variant = {"name": name, "files": [item]}
                if name == "apiElements":
                    variant["dependencies"] = [kotlin]
                if name == "runtimeElements":
                    variant.update(runtime)
                variants.append(variant)
            component = {"group": GROUP, "module": module, "version": VERSION}
            model.write_text(json.dumps({"component": component, "variants": variants}))
            metadata(module, files, {module: files}, {key: (KOTLIN[0], "compile")})

        verify({"dependencies": [kotlin]})
        for runtime in (
            {"dependencies": [newer, kotlin]},
            {"dependencies": [kotlin], "dependencyConstraints": [newer]},
            {"dependencies": [{**kotlin, "version": {"requires": KOTLIN[0], "strictly": KOTLIN[1]}}]},
        ):
            with self.subTest(runtime=runtime), self.assertRaisesRegex(AssertionError, "runtimeElements"):
                verify(runtime)

    def test_redirect_must_reach_the_matching_child_variant(self):
        name = "reflekt-core"
        target = {"group": GROUP, "module": name, "version": VERSION,
                  "url": f"../../{name}/{VERSION}/{name}-{VERSION}.module"}
        model = {"component": {"group": GROUP, "module": COMPILER, "version": VERSION},
                 "variants": [{"name": "k250ApiElements-published", "available-at": target}]}
        file = self.root / "module"
        file.write_text(json.dumps(model))
        tooling = self.root / "tooling"
        tooling.write_text(json.dumps({"buildSystem": "Gradle", "projectTargets": ["jvm"]}))
        files = {".module": file, "-kotlin-tooling-metadata.json": tooling}
        with self.assertRaisesRegex(AssertionError, "redirect"):
            metadata(COMPILER, files, {COMPILER: files, name: {}}, {})

    def test_core_sources_include_current_java_kotlin_and_shared_contract(self):
        main = ROOT / "core/src/main"
        entries = {path.relative_to(base).as_posix(): path.read_bytes()
                   for base in (main / "java", main / "kotlin", ROOT / "shared")
                   for path in base.rglob("*") if path.suffix in (".java", ".kt")}
        binary, sources = self.root / "core.jar", self.root / "sources.jar"
        with ZipFile(binary, "w") as jar:
            jar.writestr("io/heapy/reflekt/index/TypeEntry.class", b"fixture")

        def verify(files):
            with ZipFile(sources, "w") as jar:
                for name, body in files.items():
                    jar.writestr(name, body)
            archive("reflekt-core", {".jar": binary, "-sources.jar": sources}, False)

        verify(entries)
        for key in ("index/Publication.java", "index/TypeEntry.kt", "contract/IndexFormat.kt"):
            path = "io/heapy/reflekt/" + key
            self.assertIn(path, entries)
            for stale in (False, True):
                changed = entries.copy()
                if stale:
                    changed[path] += b"// stale"
                else:
                    del changed[path]
                with self.subTest(path=path, stale=stale), self.assertRaisesRegex(AssertionError, key):
                    verify(changed)
        with self.assertRaisesRegex(AssertionError, "test/Hidden.kt"):
            verify({**entries, "test/Hidden.kt": b"private class Hidden"})

    def test_compiler_spi_type_and_each_embedded_target(self):
        sources = self.root / "sources.jar"
        def write_sources(omit=None):
            with ZipFile(sources, "w") as jar:
                for name, file in source_inputs(COMPILER + "-k250"):
                    if not omit or not name.startswith(omit):
                        jar.write(file, name)

        write_sources()
        binary = self.root / "compiler.jar"

        def inspect(processor="DevKitProcessor", versions=KOTLIN, advertised=KOTLIN):
            with ZipFile(binary, "w") as jar:
                jar.writestr("META-INF/services/", "")
                jar.writestr(f"META-INF/kotlin/plugin/{GROUP}/versions.txt", "\n".join(advertised))
                for kind, service, actual in (("DevKitProcessor", "CommandLineProcessor", processor),
                                               ("DevKitRegistrar", "CompilerPluginRegistrar", "DevKitRegistrar")):
                    jar.writestr(f"io/heapy/reflekt/{kind}.class", b"fixture")
                    jar.writestr(f"META-INF/services/org.jetbrains.kotlin.compiler.plugin.{service}", f"{GROUP}.{actual}")
                for version in versions:
                    for kind in ("Options", "Registrar"):
                        jar.writestr(f"META-INF/kotlin/plugin/{GROUP}/versions/{version}/io/heapy/reflekt/plugin/{kind}.class",
                                     b"fixture")
            archive(COMPILER + "-k250", {".jar": binary, "-sources.jar": sources}, False)

        inspect()
        with self.assertRaisesRegex(AssertionError, "SPI"):
            inspect("DevKitRegistrar")
        with self.assertRaisesRegex(AssertionError, "2.4.21"):
            inspect(versions=KOTLIN[1:])
        with self.assertRaisesRegex(AssertionError, "DevKit targets"):
            inspect(advertised=(*KOTLIN, "2.5.20-Beta1"))
        write_sources(omit="k2421Main/")
        with self.assertRaisesRegex(AssertionError, "k2421Main/"):
            inspect()
