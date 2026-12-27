"""Check serialization-generated members against Full and Lite, including plugin ordering."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = Path(__file__).with_suffix("")


def verify(version):
    release, = [line.split("=", 1)[1] for line in (ROOT / "gradle.properties").read_text().splitlines()
                if line.startswith("version=")]
    out = ROOT / "build" / f"serialization-results-{version}"
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="serialization-", dir=ROOT / "build") as directory:
        project = Path(directory)
        shutil.copytree(FIXTURE, project, dirs_exist_ok=True)
        shutil.copyfile(ROOT / "integration/gradle.properties", project / "gradle.properties")
        engines = ("full", "lite", "first", "firstLite", "last", "lastLite")
        for name in engines:
            (project / name).mkdir()
        command = [ROOT / "gradlew", "-p", project, "--console=plain", "--no-build-cache",
                   f"-Pcompiler={version}", f"-PreflektVersion={release}"]

        def run(log_name, *tasks):
            log = out / log_name
            with log.open("w") as stream:
                result = subprocess.run([*command, *tasks], cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
            return result.returncode, log.read_text()

        status, output = run("matrix.log", ":probe")
        if status:
            raise RuntimeError(output[-8192:])
        lines = [line for line in output.splitlines() if line.startswith("Reply ")]
        if len(lines) != len(engines) or len(set(lines)) != 1:
            raise AssertionError(lines)
        # Exercise the lazy compiler classpath after configuration has been serialized and restored.
        cached = [":first:compileKotlin", ":last:compileKotlin", ":multiplatform:compileKotlinJvm",
                  "--configuration-cache", "--configuration-cache-problems=fail", "--offline"]
        for number, expected in enumerate(("entry stored", "entry reused")):
            status, output = run(f"cache-{number}.log", *cached)
            if status or f"Configuration cache {expected}." not in output:
                raise AssertionError(output[-4096:])
            for path in cached[:3]:
                if f"> Task {path} UP-TO-DATE" not in output:
                    raise AssertionError(output[-4096:])

        status, output = run("conflict.log", ":first:compileKotlin", "-Pconflict")
        if status == 0 or not all(text in output for text in
                                   ("constraint cycle", "io.heapy.reflekt", "org.jetbrains.kotlinx.serialization")):
            raise AssertionError(output[-4096:])
        print(f"Kotlin {version} matched {len(lines)} serialization probes, JVM/JS scope and order conflict")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=("2.4.21", "2.5.0"), default="2.5.0")
    verify(parser.parse_args().kotlin)
