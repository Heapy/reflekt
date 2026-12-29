"""Keep the coverage claim independent of the planner and reject overbroad skips."""
from contextlib import redirect_stdout
from hashlib import sha256
from io import StringIO
import itertools
import json
import os
import runpy
import subprocess
import sys
import re
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from gradle_distribution import CHECKSUMS, wrapper

from . import consumer
from .preview import PreviewUnavailable, targets
from .android import IMAGES, TOOLS, revision

from .consumer import ROOT
from .matrix import CURRENT, EAP, GRADLE, KOTLIN, MINIMUM, plan


class PreviewTest(unittest.TestCase):
    def setUp(self):
        self.main = runpy.run_path(ROOT / "integration/compatibility.py")["main"]
        self.repo = Path("preview-repository")
        self.called = []
        self.out = StringIO()

    def probe(self, *failures, publish_error=None, local=False):
        def publish():
            if publish_error is not None:
                raise publish_error
            return self.repo

        def exercise(version, jdk, gradle, pinned, repo):
            self.called.append((version, pinned, repo))
            if version in failures:
                raise AssertionError("consumer failed")

        args = ["local", "--kotlin", EAP, "--jdk", "17"] if local else ["run", str(len(plan()["stable"]))]
        with patch.dict(self.main.__globals__, publish=publish, exercise=exercise), \
                patch.object(sys, "argv", ["compatibility.py", *args]), redirect_stdout(self.out):
            self.main()

    def check_all(self):
        [row] = plan()["eap"]
        self.assertCountEqual([(version, dict(row, kotlin=version), self.repo) for version in (*KOTLIN, EAP)],
                              self.called)

    def test_preview_consumer_warning_does_not_skip_stable_consumers(self):
        self.probe(EAP)
        self.check_all()
        self.assertIn(f"::warning::Kotlin {EAP} consumer", self.out.getvalue())

    def test_failed_publication_explains_why_consumers_were_skipped(self):
        self.probe(publish_error=PreviewUnavailable("publication failed"))
        self.assertEqual(self.called, [])
        self.assertIn(f"::warning::Kotlin {EAP} publication", self.out.getvalue())
        self.assertIn("consumers skipped", self.out.getvalue())

    def test_preview_without_a_stable_devkit_target_remains_blocking(self):
        with tempfile.TemporaryDirectory() as work:
            jar = Path(work) / "missing-stable.jar"
            for stable in KOTLIN:
                with ZipFile(jar, "w") as archive:
                    archive.writestr("META-INF/kotlin/plugin/io.heapy.reflekt/versions.txt", f"{stable}\n{EAP}")
                with self.assertRaisesRegex(AssertionError, "DevKit targets") as issue:
                    targets(jar)
                with self.assertRaisesRegex(AssertionError, "DevKit targets"):
                    self.probe(publish_error=issue.exception)
        self.assertNotIn("::warning::", self.out.getvalue())

    def test_stable_failure_on_preview_is_blocking_and_names_the_consumer(self):
        for version in KOTLIN:
            with self.subTest(version=version):
                self.called.clear()
                with self.assertRaises(AssertionError) as failure:
                    self.probe(version)
                self.assertIn(version, str(failure.exception))
                self.check_all()
                self.assertNotIn("::warning::", self.out.getvalue())
        workflow = (ROOT / ".github/workflows/compatibility.yml").read_text()
        jvm = workflow.split("\n  jvm:\n")[1].split("\n  android:\n")[0]
        self.assertIn("python integration/compatibility.py run", jvm)
        self.assertNotIn("continue-on-error:", jvm)

    def test_eap_warning_cannot_hide_simultaneous_stable_failures(self):
        with self.assertRaises(AssertionError) as failure:
            self.probe(*KOTLIN, EAP)
        for version in KOTLIN:
            self.assertIn(version, str(failure.exception))
        self.check_all()
        self.assertIn(f"::warning::Kotlin {EAP} consumer", self.out.getvalue())

    def test_local_preview_remains_strict(self):
        with self.assertRaises(AssertionError):
            self.probe(EAP, local=True)


class WrapperDownloadTest(unittest.TestCase):
    def test_only_the_selected_distribution_dns_failure_is_retried(self):
        outage = (f"Downloading https://services.gradle.org/distributions/gradle-{CURRENT}-bin.zip\n"
                  "Exception in thread \"main\" java.net.UnknownHostException: services.gradle.org\n"
                  "    at org.gradle.wrapper.Download.download(SourceFile:1)\n")
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            script = wrapper(folder, CURRENT)
            banner = f"Gradle {CURRENT}\n"
            success = subprocess.CompletedProcess([], 0, banner)
            fail = subprocess.CompletedProcess([], 1, outage)
            with (patch.object(consumer.subprocess, "run", side_effect=[fail, success]) as launch,
                  patch("time.sleep") as wait):
                self.assertEqual(consumer.distribution_banner(script, CURRENT), banner)
                self.assertEqual(2, launch.call_count)
                wait.assert_called_once_with(30)
                for call in launch.call_args_list:
                    self.assertEqual([str(script), "--console=plain", "--version"], call.args[0])
                self.assertEqual(outage, (folder / "version-1.log").read_text())
                self.assertEqual(banner, (folder / "version.log").read_text())
            for error in (
                outage.replace(CURRENT, MINIMUM), outage.replace("services.gradle.org", "example.org"),
                outage + "> Task :compileKotlin FAILED\n", outage + "e: broken source\n",
                outage.replace("UnknownHostException", "SocketException"),
                outage + "Verification of Gradle distribution failed!\n",
            ):
                with (self.subTest(error=error), patch("time.sleep") as wait,
                      patch.object(consumer.subprocess, "run", return_value=subprocess.CompletedProcess([], 1, error)) as launch):
                    with self.assertRaises(AssertionError):
                        consumer.distribution_banner(script, CURRENT)
                    launch.assert_called_once()
                    wait.assert_not_called()
            with (patch.object(consumer.subprocess, "run", return_value=fail) as launch,
                  patch("time.sleep") as wait):
                with self.assertRaisesRegex(AssertionError, "version.log"):
                    consumer.distribution_banner(script, CURRENT)
                self.assertEqual(3, launch.call_count)
                self.assertEqual(2, wait.call_count)


class CoverageTest(unittest.TestCase):
    def test_alternate_apple_image_preserves_row_order_and_pinned_archives(self):
        expected = plan()
        apple = [row for row in expected["stable"] if (row["os"], row["arch"]) == ("macos", "arm64")]
        self.assertTrue(apple)
        for row in apple:
            self.assertEqual("macos-26", row["runner"])
            row["runner"] = "xcode-27"
        self.assertEqual(expected, plan(apple_image="xcode-27"))
        with self.assertRaisesRegex(ValueError, "Unsupported macOS ARM64 runner"):
            plan(apple_image="macos-26-intel")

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


class JdkArchiveTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.output = self.root / "output"
        self.case = dict(plan()["stable"][0], sha256=sha256(b"valid").hexdigest())
        self.archive = runpy.run_path(str(ROOT / "integration/compatibility.py"))["archive"]

    def fetch(self, *outcomes):
        self.calls = []

        def curl(command, **options):
            target = Path(command[command.index("--output") + 1])
            self.assertFalse(target.exists(), "A partial archive was reused")
            self.calls.append((command, options.get("timeout")))
            code, http, data = outcomes[len(self.calls) - 1]
            target.write_bytes(data)
            if code is None:
                raise subprocess.TimeoutExpired(command, options.get("timeout"))
            result = subprocess.CompletedProcess(command, code, stdout=str(http))
            if options.get("check"):
                result.check_returncode()
            return result

        with patch.dict(os.environ, {"RUNNER_TEMP": str(self.root), "GITHUB_OUTPUT": str(self.output)}), \
                patch.object(subprocess, "run", curl), patch("time.sleep"):
            self.archive(self.case)

    def test_slow_truncated_and_unresponsive_downloads_can_recover(self):
        for fault in ((28, 200, b"slow"), (18, 200, b"part"), (None, 0, b""), (22, 429, b"")):
            with self.subTest(fault=fault):
                self.fetch(fault, (0, 200, b"valid"))
                self.assertEqual(len(self.calls), 2)
                for command, timeout in self.calls:
                    self.assertEqual(command[0], "curl")
                    self.assertNotIn("--retry", command)
                    self.assertEqual(command[command.index("--proto") + 1], "=https")
                    self.assertEqual(command[command.index("--proto-redir") + 1], "=https")
                    self.assertNotIn("--insecure", command)
                    self.assertTrue(0 < int(command[command.index("--connect-timeout") + 1]) <= 20)
                    self.assertTrue(0 < int(command[command.index("--speed-time") + 1]) <= 30)
                    self.assertGreater(int(command[command.index("--speed-limit") + 1]), 0)
                    self.assertTrue(0 < int(command[command.index("--max-time") + 1]) <= timeout <= 200)
                [line] = self.output.read_text().splitlines()
                self.assertTrue(line.startswith("archive="))
                target = Path(line.removeprefix("archive="))
                self.assertEqual(target.name, self.case["url"].split("/")[-1])
                self.assertEqual(target.read_bytes(), b"valid")
                self.output.unlink()

    def test_corrupt_content_is_rejected_by_sha_without_another_request(self):
        with self.assertRaisesRegex(AssertionError, "Wrong SHA-256"):
            self.fetch((0, 200, b"wrong"), (0, 200, b"valid"))
        self.assertEqual(len(self.calls), 1)
        self.assertEqual(list(self.root.iterdir()), [])

    def test_permanent_failures_never_publish_or_retry(self):
        for fault in ((22, 404, b"missing"), (60, 0, b"tls"), (0, 404, b"valid")):
            with self.subTest(fault=fault):
                with self.assertRaisesRegex(RuntimeError, "JDK download failed"):
                    self.fetch(fault, (0, 200, b"valid"))
                self.assertEqual(len(self.calls), 1)
                self.assertEqual(list(self.root.iterdir()), [])

    def test_repeated_truncation_has_a_finite_budget(self):
        with self.assertRaisesRegex(RuntimeError, "curl exit 18"):
            self.fetch(*[(18, 200, b"truncated")] * 4)
        self.assertEqual(len(self.calls), 3)
        self.assertEqual(list(self.root.iterdir()), [])
