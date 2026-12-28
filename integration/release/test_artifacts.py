"""Negative controls for release checks independent of a Gradle invocation."""
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from . import GROUP, KOTLIN, LIBRARIES, ROOT, VERSION
from .artifacts import COMPILER, PLUGIN, PORTABLE, archive, compare, compiler_guides, source_inputs
from .site import links


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def plugin(self, name, implementation="ReflektPlugin", stale=False):
        jar = self.root / f"{name}.jar"
        with ZipFile(jar, "w") as out:
            for marker, kind in ((GROUP, implementation), (GROUP + ".portable", "PortablePlugin")):
                out.writestr(f"META-INF/gradle-plugins/{marker}.properties",
                             f"implementation-class={GROUP}.{kind}\ncompatibility.feature.configuration-cache=UNDECLARED\n")
            for kind in ("ReflektPlugin", "PortablePlugin"):
                out.writestr(f"io/heapy/reflekt/{kind}.class", b"fixture")
            if stale:
                out.writestr("META-INF/services/", "")
        sources = self.root / "sources.jar"
        with ZipFile(sources, "w") as out:
            for path, file in source_inputs(PLUGIN):
                out.write(file, path)
        return {".jar": jar, "-sources.jar": sources}

    def test_gradle_descriptors_distinguish_implementations(self):
        archive(PLUGIN, self.plugin("ok"), False)
        for implementation in ("Missing", "PortablePlugin"):
            with self.assertRaisesRegex(AssertionError, "Broken plugin descriptor"):
                archive(PLUGIN, self.plugin("broken", implementation), False)

    def test_klib_requires_one_exact_compiler_version(self):
        files = {".klib": self.root / "catalog.klib", "-sources.jar": self.root / "sources.jar"}
        with ZipFile(files["-sources.jar"], "w") as jar:
            jar.write(ROOT / "portable/catalog/src/commonMain/kotlin/Catalog.kt", "commonMain/Catalog.kt")

        def verify(manifest, kotlin):
            with ZipFile(files[".klib"], "w") as lib:
                lib.writestr("default/manifest", f"abi_version=1.8.0\n{manifest}\n")
                lib.writestr("default/ir/strings.knt", b"src/commonMain/kotlin/Catalog.kt")
            return archive(PORTABLE + "-js", files, False, kotlin=kotlin)

        for kotlin in KOTLIN:
            other = next(version for version in KOTLIN if version != kotlin)
            entry = f"compiler_version={kotlin}"
            self.assertEqual(kotlin, verify(entry, kotlin))
            for value in ("", "other_" + entry, entry + "-RC", f"compiler_version={other}",
                          entry + "\n" + entry, entry + "\ncompiler_version=" + other,
                          entry + "\n compiler_version = " + other, entry + "\ncompiler_version:" + other):
                with self.subTest(entry=value), self.assertRaisesRegex(AssertionError, "compiler_version"):
                    verify(value, kotlin)
        with self.assertRaisesRegex(AssertionError, "Missing KLIB"):
            archive(PORTABLE + "-linuxx64", {"-sources.jar": files["-sources.jar"]}, False, kotlin=KOTLIN[0])

    def test_api_publication_needs_the_documentation_classifier(self):
        with self.assertRaisesRegex(AssertionError, "missing Javadoc"):
            archive(PLUGIN, self.plugin("undocumented"), True)

    def test_wrong_dokka_module_is_rejected(self):
        files = self.plugin("undocumented")
        docs = files["-javadoc.jar"] = self.root / "docs.jar"
        with ZipFile(docs, "w") as jar:
            jar.writestr("index.html", "<title>reflekt-core</title>" + " " * 120)
            jar.writestr("reflekt-core/io.heapy.reflekt.index/index.html", "Index")
        with self.assertRaisesRegex(AssertionError, "Dokka"):
            archive(PLUGIN, files, True)

    def test_each_devkit_guide_must_include_generated_assets(self):
        module = COMPILER + "-k250"
        files = {module + ".pom": self.root / "compiler.pom"}
        with self.assertRaisesRegex(AssertionError, "Missing .*javadoc"):
            compiler_guides(files, self.root)
        docs = files[module + "-javadoc.jar"] = self.root / "guide.jar"
        pages = ["operations.html", "measurements.json", "migration.html", "performance.html"]
        pages.extend(f"operations-{version}.tsv" for version in KOTLIN)
        for page in pages:
            (self.root / page).write_text(page)
        with ZipFile(docs, "w") as jar:
            jar.writestr("index.html", "compiler guide")
            for page in pages:
                jar.write(self.root / page, page)
        compiler_guides(files, self.root)
        for page in pages:
            with self.subTest(page=page), self.assertRaisesRegex(AssertionError, "Missing or stale"):
                (self.root / page).write_text("new")
                try:
                    compiler_guides(files, self.root)
                finally:
                    (self.root / page).write_text(page)

    def test_stale_service_directory(self):
        with self.assertRaisesRegex(AssertionError, "Unexpected SPI"):
            archive(PLUGIN, self.plugin("stale", stale=True), False)

    def test_reproducibility_reports_the_changed_payload(self):
        left = self.plugin("before")
        right = self.plugin("after", "Missing")
        output = self.root / "report.json"
        with self.assertRaisesRegex(AssertionError, "Different outputs"):
            compare(left, right, output)
        changed = json.loads(output.read_text())["differences"]
        self.assertIn(f"META-INF/gradle-plugins/{GROUP}.properties", changed[".jar"])

    def test_versioned_and_relative_links(self):
        site = self.root / "site"
        for root in (site, site / VERSION):
            root.mkdir()
            for page in ("index", "operations", "performance", "migration"):
                (root / f"{page}.html").write_text('<p id="calls">KCallable.callSuspendBy</p>')
            (root / "measurements.json").write_text("{}")
        for module in LIBRARIES:
            folder = site / VERSION / "api" / f"reflekt-{module}"
            folder.mkdir(parents=True)
            (folder / "index.html").write_text('<a href="type.html">Type</a>')
            (folder / "type.html").touch()
        document = site / "index.html"
        url = f"https://heapy.github.io/reflekt/{VERSION}/operations.html#calls"
        output = self.root / "links.json"
        document.write_text(f'<a href="{url}">Operations</a>')
        self.assertEqual(len(LIBRARIES) + 1, links(site, output))
        document.write_text(f'<a href="{url}-missing">Broken</a><img src="absent.png">')
        with self.assertRaisesRegex(AssertionError, "Broken site references"):
            links(site, output)
        self.assertEqual(["missing fragment", "missing file"], [r[2] for r in json.loads(output.read_text())["invalid"]])

        repository = "https://github.com/Heapy/reflekt/"
        for target in ("blob/master/docs/architecture.md#missing", "tree/master/absent", "actions/workflows/absent.yml"):
            document.write_text(f'<a href="{repository}{target}">Broken source</a>')
            with self.assertRaisesRegex(AssertionError, "Broken site references"):
                links(site, output)
