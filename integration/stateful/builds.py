"""Run two independent module trees in one Gradle invocation. Only the reference tree is cleaned."""
from pathlib import Path
import json
from hashlib import sha256
import re
import shutil
import subprocess
from urllib.parse import unquote, urlsplit
from zipfile import ZipFile, ZIP_DEFLATED

from optimization_matrix import PASSES

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = Path(__file__).with_name("fixture")
VERSION = re.search(r"^version=(.+)$", (ROOT / "gradle.properties").read_text(), re.M)[1]


def source(project, name):
    module, filename = name.split("/", 1)
    root = project / module / "src/main/kotlin"
    file = root / filename
    if module not in ("app", "api") or not file.resolve().is_relative_to(root.resolve()):
        raise ValueError(name)
    return file


def snapshot(project, archive):
    # Store class files verbatim, including debug attributes. ZIP timestamps are not class bytes.
    with ZipFile(archive, "w", ZIP_DEFLATED) as out:
        for module in ("app", "api"):
            for folder in ("classes/kotlin/main", "reflekt/main"):
                root = project / module / "build" / folder
                for file in sorted(root.rglob("*")):
                    if file.is_file():
                        out.write(file, file.relative_to(project).as_posix())
        for jar in ("api/build/libs/api.jar", "app/vendor/external.jar"):
            if (project / jar).exists():
                with ZipFile(project / jar) as dependency:
                    for part in dependency.infolist():
                        if not part.is_dir():
                            out.writestr(f"{jar}!/{part.filename}", dependency.read(part))


class Project:
    def __init__(self, work, fixture, kotlin, passes, mutant=False):
        self.work = work
        self.root = work / "project"
        shutil.copytree(fixture, self.root, ignore=shutil.ignore_patterns("app", "api"))
        for side in ("ic", "fresh"):
            for module in ("api", "app"):
                shutil.copytree(fixture / module, self.root / side / module)
        disabled = ",".join(p for p in PASSES if p not in passes)
        self.external = (fixture / "app/src/main/kotlin/External.kt").read_bytes()
        self.command = [str(ROOT / "gradlew"), "-p", str(self.root), "--no-build-cache", "--no-parallel", "--continue",
                        "--console=plain", "--warning-mode=fail", "-Pkotlin.incremental=true", f"-Pcompiler={kotlin}", f"-Pdisabled={disabled}",
                        f"-PreflektVersion={VERSION}", f"-PfixtureRepository={ROOT / 'build/repo'}"]
        if mutant:
            self.command.append("-PkeepDeleted=true")
        status, output = self.gradle(work / "dependencies.log", ":first:jar", ":second:jar", ":ic:app:classpath")
        if status:
            raise RuntimeError(f"Dependency compilation failed in {work}/dependencies.log")
        self.command.append("--offline")  # All toolchains and consumer dependencies are now resolved.
        self.vendors = {name: self.root / name / f"build/libs/{name}.jar" for name in ("first", "second")}
        self.classpath = [Path(p) for p in re.findall(r"^CLASSPATH (.+)$", output, re.M)] + list(self.vendors.values())
        if not any(path.name.startswith("reflekt-compiler-") for path in self.classpath):
            raise RuntimeError("Missing compiler plugin on the fixture classpath")
        compilers = [path.name for path in self.classpath if path.name.startswith("kotlin-compiler-embeddable-")]
        if compilers != [f"kotlin-compiler-embeddable-{kotlin}.jar"]:
            raise RuntimeError(f"Expected Kotlin {kotlin}, got {compilers}")

    def gradle(self, log, *tasks):
        with log.open("wb") as stream:
            run = subprocess.run(self.command + list(tasks), cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
        return run.returncode, log.read_text()

    def update(self, state, before, edit):
        old = before.sources() if before else {}
        new = state.sources()
        for side in ("ic", "fresh"):
            project = self.root / side
            if side == "ic" and edit.get("mutant"):
                shutil.copytree(project / "app/build/classes/kotlin/main/routes", project / "app/orphans/routes")
            for name in old.keys() - new.keys():
                source(project, name).unlink()
            for name, text in new.items():
                if old.get(name) != text:
                    dest = source(project, name)
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    dest.write_text(text)
            if before and before.detached != state.detached:
                method = b'package app\n\nfun external() = "detached"\n' if state.detached else self.external
                source(project, "app/External.kt").write_bytes(method)
            if not before or before.dependency != state.dependency:
                vendor = project / "app/vendor/external.jar"
                vendor.parent.mkdir(exist_ok=True)
                if state.dependency is None:
                    vendor.unlink()
                else:
                    shutil.copyfile(self.vendors[state.dependency], vendor)

    def build(self, number, state, before, edit):
        folder = self.work / f"{number:03}-{edit['op']}"
        folder.mkdir()
        self.update(state, before, edit)
        inputs = {}
        for side in ("ic", "fresh"):
            project = self.root / side
            inputs[side] = {file.relative_to(project).as_posix(): sha256(file.read_bytes()).hexdigest()
                            for module in ("app", "api") for file in (project / module / "src").rglob("*") if file.is_file()}
        if inputs["ic"] != inputs["fresh"]:
            raise RuntimeError(f"Different source trees at {folder}")
        (folder / "sources.json").write_text(json.dumps(inputs["fresh"], sort_keys=True, indent=2) + "\n")
        reports = self.root / "build/reports/kotlin-build"
        prior = set(reports.glob("*.txt"))
        tasks = [":fresh:api:clean", ":fresh:app:clean", ":fresh:app:run", ":ic:app:run"]
        if not before:
            tasks[:0] = [":ic:api:clean", ":ic:app:clean"]
        elif not before.expected():
            tasks.append("--info")  # Require Gradle's specific invalidation cause after a failed task.
        status, output = self.gradle(folder / "build.log", *tasks)
        files = re.findall(r"^Kotlin build report is written to (file:.+)$", output, re.M)
        current = set(reports.glob("*.txt")) - prior
        if len(files) != 1 or current != {Path(unquote(urlsplit(files[0]).path))}:
            raise RuntimeError(f"Missing fresh Kotlin report in {folder}/build.log")
        shutil.copyfile(current.pop(), folder / "kotlin.txt")
        (folder / "exit.txt").write_text(f"{status}\n")
        for side in ("ic", "fresh"):
            snapshot(self.root / side, folder / f"{side}.zip")
        return folder
