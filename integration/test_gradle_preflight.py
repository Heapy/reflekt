"""A broken consumer or malformed Gradle script must never be treated as a transfer failure."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from gradle_preflight import consumer_help, resolve_only, kotlin_toolchain, missing_marker, throttled_classpath


def failed(details):
    return f"FAILURE: Build failed with an exception.\n\n* What went wrong:\n{details}\n\n* Try:\n> Run with --info.\n"


def marker(version="2.4.21", plugin="org.jetbrains.kotlin.jvm"):
    return failed(f"""Plugin [id: '{plugin}', version: '{version}', apply: false] was not found in any of the following sources:

- Gradle Core Plugins (plugin is not in 'org.gradle' namespace)
- Included Builds (No included builds contain this plugin)
- Plugin Repositories (could not resolve plugin artifact '{plugin}:{plugin}.gradle.plugin:{version}')
  Searched in the following repositories:
    MavenRepo
    Gradle Central Plugin Repository""")


class PreflightTest(unittest.TestCase):
    def attempts(self, output, retryable, *, failures=1, compiler=None, devkit=False):
        script = """
import sys
from pathlib import Path
log=Path("attempts")
with log.open("a") as out:
    print(" ".join(sys.argv[1:]),file=out)
if len(log.read_text().splitlines()) <= int(Path("failures").read_text()):
    print(Path("diagnostic").read_text())
    sys.exit(24)
"""
        with tempfile.TemporaryDirectory() as folder, redirect_stdout(io.StringIO()):
            root = Path(folder)
            (root / "diagnostic").write_text(output)
            (root / "failures").write_text(str(failures))
            outcome = 0
            try:
                resolve_only([sys.executable, "-c", script], root, retryable, waits=(0, 0),
                             compiler=compiler, devkit=devkit)
            except subprocess.CalledProcessError as error:
                outcome = error.returncode
            calls = (root / "attempts").read_text().splitlines()
            for call in calls:
                if devkit:
                    self.assertEqual(call.split()[-2:], ["--dry-run", ":reflekt-compiler:assemble"])
                else:
                    self.assertEqual(call.split()[-1], "help")
                self.assertNotIn("reflektVersion", call)
                self.assertNotIn("publishAllPublications", call)
            return outcome, calls

    def test_zero_exit_with_new_kotlin_errors_or_reports_stops_before_the_clean_build(self):
        for path in (".kotlin/errors/fus.log", ".gradle/kotlin/errors/fus.log", "build/reports/kotlin-build/help.txt"):
            with self.subTest(path=path), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                (root / path).parent.mkdir(parents=True)
                script = f"from pathlib import Path; Path({path!r}).write_text('unexpected')"
                with self.assertRaisesRegex(RuntimeError, "Gradle help"):
                    consumer_help([sys.executable, "-c", script], root, ["compiler=2.4.21"])
                self.assertEqual((root / path).read_text(), "unexpected")

    def test_redirected_pom_requires_one_matching_chain(self):
        module = "org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.21"
        path = "org/jetbrains/kotlin/kotlin-metadata-jvm/2.4.21/kotlin-metadata-jvm-2.4.21.pom"
        buildscript = ("buildscript of root project 'reflekt-consumer' > "
                       "io.heapy.reflekt:io.heapy.reflekt.gradle.plugin:2.0.0-SNAPSHOT:20261227.083738-1 > "
                       "io.heapy.reflekt:reflekt-gradle-plugin:2.0.0-SNAPSHOT:20261227.083738-1")
        transfer = failed(f"""A problem occurred configuring root project 'reflekt-consumer'.
> Could not resolve all artifacts for configuration 'classpath'.
   > Could not resolve {module}.
     Required by:
         {buildscript}
      > Could not resolve {module}.
         > Could not get resource 'https://plugins.gradle.org/m2/{path}'.
            > Could not GET 'https://repo.maven.apache.org/maven2/{path}'.
               > Received status code 429 from server: Too Many Requests""")
        status, calls = self.attempts(transfer, throttled_classpath)
        self.assertEqual((0, 2), (status, len(calls)))
        self.assertEqual(calls[0], calls[1])
        for failure in (transfer.replace("429", "500"), transfer.replace("classpath", "runtimeClasspath"),
                        transfer.replace(".pom", ".jar"), transfer.replace(module, module + "-other", 1),
                        transfer.replace(path, path.replace("2.4.21", "2.5.0")),
                        transfer.replace(path, path + ".sha256", 1),
                        transfer.replace("plugins.gradle.org", "example.org"),
                        transfer.replace("repo.maven.apache.org", "other.invalid"),
                        transfer.replace("reflekt-consumer", "other", 1),
                        transfer.replace(buildscript, "compilation failed"),
                        transfer.replace(buildscript, buildscript + "\n         " + buildscript),
                        "> Task :app:compileKotlin\n" + transfer, "e: bad source\n" + transfer, transfer + transfer):
            with self.subTest(failure=failure[:75]):
                status, calls = self.attempts(failure, throttled_classpath)
                self.assertEqual((24, 1), (status, len(calls)))

    def test_resolve_compile_dependencies_only_before_running_any_task(self):
        jar = "kotlin-reflect-2.5.0.jar"
        path = f"org/jetbrains/kotlin/kotlin-reflect/2.5.0/{jar}"
        url = f"https://repo.maven.apache.org/maven2/{path}"
        transfer = failed(f"""A problem occurred configuring project ':lib'.
> Could not resolve all files for configuration ':lib:compileClasspath'.
   > Could not download {jar} (org.jetbrains.kotlin:kotlin-reflect:2.5.0)
      > Could not get resource '{url}'.
         > Could not GET '{url}'.
            > Received status code 429 from server: Too Many Requests""")
        mirror = "maven-central.storage-download.googleapis.com"
        for source in (transfer, transfer.replace("repo.maven.apache.org", mirror)):
            for request in ("GET", "HEAD"):
                status, calls = self.attempts(source.replace("GET", request), throttled_classpath)
                self.assertEqual((0, 2), (status, len(calls)))
                self.assertEqual(calls[0], calls[1])
        for failure in (transfer.replace("429", "500"), transfer.replace(":lib", ":app", 1),
                        transfer.replace("repo.maven.apache.org", mirror, 1),
                        transfer.replace("compileClasspath", "runtimeClasspath"),
                        transfer.replace("org.jetbrains.kotlin:", "elsewhere:", 1),
                        transfer.replace(jar, "wrong.jar", 1),
                        transfer.replace(url, url + ".sha256", 1),
                        transfer.replace(path, path.replace("2.5.0", "2.4.21")),
                        transfer.replace("repo.maven.apache.org", "other.invalid"),
                        transfer.replace("A problem occurred configuring project ':lib'.",
                                         "Execution failed for task ':lib:compileKotlin'."),
                        "> Task :lib:compileKotlin\n" + transfer, "e: failed\n" + transfer, transfer + transfer):
            with self.subTest(failure=failure[:75]):
                status, calls = self.attempts(failure, throttled_classpath)
                self.assertEqual((24, 1), (status, len(calls)))

    def test_consumer_scripts_never_retry_the_real_task(self):
        source = Path(__file__).resolve().parent
        for script, action, required in (("closed.sh", "android", ":app:closedClasspath"),
                                         ("check.sh", "2.4.21", ":minimal:run")):
            with self.subTest(script=script), tempfile.TemporaryDirectory(prefix="sample project ") as folder:
                root = Path(folder)
                (root / "integration").mkdir()
                for name in (script, "sync_consumer.py", "gradle_preflight.py"):
                    shutil.copy2(source / name, root / "integration" / name)
                wrapper = root / "gradlew"
                wrapper.write_text("""#!/usr/bin/env python3
from pathlib import Path
import json
import sys
root = Path(__file__).resolve().parent
with (root / "calls").open("a") as out:
    print(json.dumps(sys.argv[1:]), file=out)
if sys.argv[-1] != "help":
    sys.exit(24)
""")
                wrapper.chmod(0o755)
                (root / "gradlew.bat").write_text('@python "%~dp0gradlew" %*\n')
                result = subprocess.run(["bash", "integration/" + script, action], cwd=root,
                                        env={**os.environ, "COMPILER": "2.4.21"}, capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                attempts = [json.loads(line) for line in (root / "calls").read_text().splitlines()]
                self.assertEqual(len(attempts), 2, attempts)
                setup, real = attempts
                self.assertEqual(setup[-1], "help")
                self.assertNotIn(required, setup)
                self.assertIn(required, real)
                self.assertEqual((root / setup[setup.index("-p") + 1]).resolve(),
                                 (root / real[real.index("-p") + 1]).resolve())
                properties = [arg for arg in real if arg.startswith("-P")]
                self.assertIn("-Pcompiler=2.4.21", properties)
                cache = Path(setup[setup.index("--project-cache-dir") + 1])
                self.assertEqual([arg for arg in setup if arg.startswith("-P")],
                                 [*properties, "-PpreflightCompile=true",
                                  f"-Pkotlin.build.report.file.output_dir={cache / 'reports'}"])
                self.assertIn("--no-build-cache", setup)
                self.assertIn("--no-configuration-cache", setup)
                self.assertFalse(cache.exists(), cache)

    def test_publication_setup_retries_only_the_reported_classpath_transfer(self):
        path = "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.7.3/kotlinx-coroutines-core-jvm-1.7.3.jar"
        transfer = failed(f"""A problem occurred configuring project ':runtime'.
> Could not resolve all artifacts for configuration 'classpath'.
   > Could not download kotlinx-coroutines-core-jvm-1.7.3.jar (org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.3)
      > Could not get resource 'https://plugins.gradle.org/m2/{path}'.
         > Could not GET 'https://repo.maven.apache.org/maven2/{path}'.
            > Received status code 429 from server: Too Many Requests""")
        status, calls = self.attempts(transfer, throttled_classpath)
        self.assertEqual((0, 2), (status, len(calls)))
        self.assertEqual(calls[0], calls[1])
        status, calls = self.attempts(transfer, throttled_classpath, failures=4)
        self.assertEqual((24, 3), (status, len(calls)))
        for failure in (transfer.replace("429", "403"), transfer.replace("classpath", "runtimeClasspath"),
                        transfer.replace("repo.maven.apache.org", "example.org"), transfer + transfer,
                        "> Task :compileKotlin FAILED\n" + transfer, "e: bad source\n" + transfer,
                        transfer.replace("Too Many Requests", "Checksum mismatch")):
            with self.subTest(failure=failure[:75]):
                status, calls = self.attempts(failure, throttled_classpath)
                self.assertEqual((24, 1), (status, len(calls)))

    def test_devkit_assembly_retries_only_a_complete_set_of_throttled_entry_point_jars(self):
        def artifact(name):
            jar = name + "-0.2.3.jar"
            url = f"https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/compiler/plugin/devkit/{name}/0.2.3/{jar}"
            return f"""   > Could not download {jar} (org.jetbrains.kotlin.compiler.plugin.devkit:{name}:0.2.3)
      > Could not get resource '{url}'.
         > Could not GET '{url}'.
            > Received status code 429 from server: Too Many Requests"""

        problem = """Could not determine the dependencies of task ':reflekt-compiler:k250Jar'.
> Could not resolve all files for configuration ':reflekt-compiler:includedEntryPoint'."""
        for name in ("compiler-plugin-runtime-k220_beta1", "compiler-plugin-runtime-compat-k220_beta1"):
            problem += "\n" + artifact(name)
            self.assertTrue(throttled_classpath(problem))
        output = failed(problem)
        code, calls = self.attempts(output, throttled_classpath, devkit=True)
        self.assertEqual((0, 2), (code, len(calls)))
        self.assertEqual(calls[0], calls[1])
        for fault in (problem.replace("429", "500", 1), problem.replace("includedEntryPoint", "other"),
                      problem.replace("k250Jar", "test"), problem.replace("beta1", "beta2", 1),
                      problem.replace("devkit/", "unrelated/", 1), problem + "\n   > Unknown failure",
                      problem.rsplit("\n", 1)[0]):
            with self.subTest(fault=fault):
                self.assertFalse(throttled_classpath(fault))
        code, calls = self.attempts("> Task :test FAILED\n" + output, throttled_classpath, devkit=True)
        self.assertEqual((24, 1), (code, len(calls)))

    def test_gradle_variants_require_a_throttled_transfer_for_every_fuzz_plugin_jar(self):
        def artifact(name, classifier):
            jar = f"{name}-2.4.21{classifier}.jar"
            path = f"org/jetbrains/kotlin/{name}/2.4.21/{jar}"
            return f"""   > Could not download {jar} (org.jetbrains.kotlin:{name}:2.4.21)
      > Could not get resource 'https://plugins.gradle.org/m2/{path}'.
         > Could not GET 'https://repo.maven.apache.org/maven2/{path}'.
            > Received status code 429 from server: Too Many Requests"""

        problem = """A problem occurred configuring root project 'reflekt-fuzz'.
> Could not resolve all artifacts for configuration 'classpath'."""
        for name, classifier in (("fus-statistics-gradle-plugin", "-gradle96"),
                                 ("kotlin-gradle-plugin-api", "-gradle96"), ("kotlin-tooling-core", "")):
            problem += "\n" + artifact(name, classifier)
            self.assertTrue(throttled_classpath(problem))
        code, calls = self.attempts(failed(problem), throttled_classpath)
        self.assertEqual((0, 2), (code, len(calls)))
        for fault in (problem.replace("gradle96", "sources"), problem.replace("gradle96", "gradle85", 1),
                      problem.replace("org.jetbrains.kotlin:", "other:", 1), problem.replace("429", "503", 1),
                      problem.replace("classpath", "runtimeClasspath"), problem.rsplit("\n", 1)[0]):
            with self.subTest(fault=fault):
                self.assertFalse(throttled_classpath(fault))

    def test_isolated_marker_recovers_after_a_short_repository_outage(self):
        elapsed = 0
        attempts = []

        def advance(seconds):
            nonlocal elapsed
            elapsed += seconds

        def gradle(command, **kwargs):
            self.assertEqual(command[-1], "help")
            self.assertIn("-Pcompiler=2.5.0", command)
            attempts.append(elapsed)
            if elapsed < 30:
                return subprocess.CompletedProcess(command, 24, marker("2.5.0"))
            self.assertIn("--refresh-dependencies", command)
            return subprocess.CompletedProcess(command, 0, "")

        with (tempfile.TemporaryDirectory() as work, redirect_stdout(io.StringIO()),
              patch("gradle_preflight.time.sleep", advance), patch("gradle_preflight.subprocess.run", gradle)):
            kotlin_toolchain(Path(work), "2.5.0")
        self.assertEqual(attempts, [0, 30])

    def test_isolated_kotlin_download_has_a_finite_budget(self):
        def retryable(problem):
            return missing_marker(problem, "2.4.21")

        status, calls = self.attempts(marker(), retryable, compiler="2.4.21")
        self.assertEqual((0, 2), (status, len(calls)))
        self.assertNotIn("--refresh-dependencies", calls[0])
        self.assertIn("--refresh-dependencies", calls[1])
        mirror = "GoogleCentral(https://maven-central.storage-download.googleapis.com/maven2/)"
        mirrored = marker().replace("MavenRepo", f"{mirror}\n    MavenRepo")
        status, calls = self.attempts(mirrored, retryable, compiler="2.4.21")
        self.assertEqual((0, 2), (status, len(calls)))
        status, calls = self.attempts(marker(plugin="org.jetbrains.kotlin.multiplatform"), retryable, failures=4, compiler="2.4.21")
        self.assertEqual((24, 3), (status, len(calls)))
        for failure in (marker("2.5.0"), marker(plugin="io.heapy.reflekt"), "e: bad source\n" + marker(),
                        "> Task :compileKotlin FAILED\n" + marker(), failed("Unexpected plugin repository"),
                        mirrored.replace("googleapis.com", "example.org"),
                        marker().replace("MavenRepo", "maven(file:/build/repo/)"),
                        marker().replace("    MavenRepo", "    maven(file:/build/repo/)\n    MavenRepo")):
            with self.subTest(failure=failure[:75]):
                status, calls = self.attempts(failure, retryable, compiler="2.4.21")
                self.assertEqual((24, 1), (status, len(calls)))
