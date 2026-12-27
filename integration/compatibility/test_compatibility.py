"""Keep the coverage claim independent of the planner and reject overbroad skips."""
import itertools
import json
import os
import subprocess
import sys
import re
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from gradle_distribution import CHECKSUMS, wrapper

from . import consumer
from .preview import targets
from .android import IMAGES, TOOLS, revision

from .consumer import ROOT
from .matrix import CURRENT, EAP, GRADLE, KOTLIN, MINIMUM, plan


class CoverageTest(unittest.TestCase):
    def test_selected_rows_cover_every_supported_pair(self):
        matrix = plan()
        dimensions = ("jdk", "vm", "os", "arch", "gradle", "kotlin")
        all_cases = set(itertools.product(
            (17, 21, 25), ("hotspot", "openj9", "graalvm"), ("linux", "macos", "windows"),
            ("x64", "arm64"), (MINIMUM, CURRENT), KOTLIN))

        def rows(label):
            return {tuple(c[dim] for dim in dimensions) for c in matrix[label]}

        impossible = {case for case in all_cases if case[2:4] == ("windows", "arm64")
                      or (case[0] == 25 and case[4] == MINIMUM)
                      or case[:4] == (25, "graalvm", "macos", "x64")}
        self.assertEqual(impossible, rows("excluded"))
        self.assertEqual(all_cases - impossible - rows("stable"), rows("not_scheduled"))
        self.assertFalse(rows("stable") & impossible)
        self.assertEqual([EAP], [row["kotlin"] for row in matrix["eap"]])
        for a, b in itertools.combinations(range(len(dimensions)), 2):
            expected = {(c[a], c[b]) for c in all_cases - impossible}
            self.assertEqual(expected, {(c[a], c[b]) for c in rows("stable")}, (a, b))

    def test_preview_requires_its_exact_devkit_target(self):
        with tempfile.TemporaryDirectory() as work:
            jar = Path(work) / "compiler.jar"
            for version in (EAP, "2.5.0", "2.5.0-Beta1", "2.5.20", "2.5.20-Beta2", "2.5.20-Beta10", "2.5.20-RC"):
                with ZipFile(jar, "w") as archive:
                    archive.writestr("META-INF/kotlin/plugin/io.heapy.reflekt/versions.txt",
                                     "\n".join((*KOTLIN, version)))
                if version == EAP:
                    self.assertEqual([*KOTLIN, EAP], targets(jar))
                else:
                    with self.assertRaisesRegex(AssertionError, "DevKit targets"):
                        targets(jar)

    def test_android_and_producer_use_the_pinned_linux_archive(self):
        row = plan()["stable"][0]
        self.assertEqual(["hotspot", 17, "linux", "x64"], [row[k] for k in ("vm", "jdk", "os", "arch")])

    def test_archive_version_must_match_the_actual_runtime(self):
        cases = (("hotspot", "jdk-17.0.21.1+2", "17.0.21.1"), ("graalvm", "jdk-25.0.2", "25.0.2"))
        for vm, release, actual in cases:
            self.assertEqual(actual, consumer.runtime_version({"vm": vm, "release": release}))

    def test_semeru_runtime_and_vendor_versions_are_independently_pinned(self):
        # The .10 vendor tag is distinct from the OpenJDK .1 patch level in these archives.
        versions = {17: "17.0.21.1+2", 21: "21.0.13.1+2-LTS", 25: "25.0.5.1+2-LTS"}
        seen = set()
        for case in plan()["stable"]:
            if case["vm"] != "openj9":
                continue
            seen.add(case["jdk"])
            runtime = versions[case["jdk"]]
            version = runtime.partition("+")[0]
            self.assertEqual(version, consumer.runtime_version(case))
            env = {"java.version": version, "java.runtime.version": runtime,
                   "java.vendor.version": case["release"].removeprefix("jdk-")}
            consumer.check_version(case, env)
            for key, wrong in (("java.version", version.removesuffix(".1")),
                               ("java.runtime.version", runtime.replace("+2", "+3")),
                               ("java.vendor.version", version)):
                with self.subTest(case=case["release"], key=key), self.assertRaises(AssertionError):
                    consumer.check_version(case, {**env, key: wrong})
        self.assertEqual(set(versions), seen)

    def test_android_toolchain_record_preserves_dex_measurements(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            out = root / "build" / "closed"
            out.mkdir(parents=True)
            sizes = out / "android.json"
            sizes.write_text('{"dexBytes": 154000}')
            for api, version in IMAGES.items():
                packages = {**TOOLS, f"system-images;android-{api};default;x86_64": version}
                for name, value in packages.items():
                    folder = root.joinpath(*name.split(";"))
                    folder.mkdir(parents=True, exist_ok=True)
                    xml = "".join(f"<{key}>{part}</{key}>" for key, part in
                                  zip(("major", "minor", "micro"), value.split(".")))
                    (folder / "package.xml").write_text(
                        f'<sdk><localPackage path="{name}"><revision>{xml}</revision></localPackage></sdk>')
                subprocess.run([sys.executable, ROOT / "integration/compatibility/android.py", api],
                               env={**os.environ, "ANDROID_HOME": work}, cwd=root, check=True)
                self.assertEqual('{"dexBytes": 154000}', sizes.read_text())
                self.assertEqual(packages, json.loads((out / "android-tools.json").read_text()))

    def test_android_revision_uses_the_installed_package(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work) / "platforms" / "android-36"
            folder.mkdir(parents=True)
            (folder / "package.xml").write_text(
                '<sdk xmlns="sdk"><dependency path="platforms;android-36"/>'
                '<localPackage path="platforms;android-36"><revision><major>2</major><minor>0</minor>'
                '</revision></localPackage></sdk>')
            self.assertEqual("2.0", revision(Path(work), "platforms;android-36"))

    def test_fresh_consumer_wrappers_are_pinned(self):
        with tempfile.TemporaryDirectory() as work:
            for version, checksum in CHECKSUMS.items():
                target = Path(work) / version
                self.assertTrue(wrapper(target, version).is_file())
                config = (target / "gradle/wrapper/gradle-wrapper.properties").read_text()
                self.assertIn(f"/gradle-{version}-bin.zip", config)
                self.assertIn(f"distributionSha256Sum={checksum}", config)

    def test_lock_and_project_agree(self):
        props = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
        self.assertIn(f"gradle-{CURRENT}-bin.zip", props)
        self.assertIn(GRADLE[CURRENT], props)
        build = (ROOT / "compiler/build.gradle.kts").read_text()
        declared = re.search(r"^val supportedKotlin = listOf\((.+)\)", build, re.M)[1]
        self.assertEqual(list(KOTLIN), re.findall(r'"([^"]+)"', declared))
        for row in plan()["stable"]:
            self.assertIn("/" + row["release"].replace("+", "%2B") + "/", row["url"])
            self.assertIn(str(row["jdk"]) + ".", row["release"])
            self.assertIn("aarch64" if row["arch"] == "arm64" else "x64", row["url"])
            self.assertIn("mac" if row["os"] == "macos" else row["os"], row["url"])
