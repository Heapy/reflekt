"""Small publication mutations with valid coordinates and matching payload digests."""
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from . import GROUP, KOTLIN, LITE, VERSION
from .artifacts import COMPILER, archive, compiler_inputs, digest, metadata, pom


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

    def test_compiler_spi_type_and_each_embedded_target(self):
        sources = self.root / "sources.jar"
        def write_sources(omit=None):
            with ZipFile(sources, "w") as jar:
                for name, file in compiler_inputs():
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
