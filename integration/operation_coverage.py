"""Correlate executed API examples with the registry and the compiler's recorded decisions."""
import argparse
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
import json
import os
import re
import shutil
import subprocess
import tempfile

from optimization_matrix import PASSES, variants
from mode_diagnostics import diagnostics, require_same
from operation_evidence import (
    CONTEXT, ProbeFailure, bytecode_check, cell, check_table, mark_failed, matrix, no_gaps, observations,
    same_control, verify_report,
)
from operation_examples import BASE, VERSIONS, generate, inventory, test_id
from replay import ROOT, record

APIS = ("KOTLIN", "LITE", "DSL")
MODULES = ("kotlin", "kotlinOriginal", "lite", "liteOriginal", "dsl")
CONTROLS = tuple(name for name in variants() if name != "enabled")
STAGES = ("baseline", "incremental", "clean", *CONTROLS)


def disabled_options(tag):
    if tag.startswith("without_") and tag not in CONTROLS:
        raise ValueError(f"Unrecognized control {tag}")
    if tag not in CONTROLS:
        return []
    return [name for name in PASSES if name not in variants()[tag]]


def stage(tag, epoch):
    disabled = disabled_options(tag)
    return dict(stage=tag, EPOCH=epoch, passes=[name for name in PASSES if name not in disabled])


def verify_control(log):
    changed = re.findall(r"Value of input property 'pluginOptions\.[^']+' has changed for task ':(\w+):compileKotlin'", log)
    expected = [name for name in MODULES if not name.endswith("Original")]
    if sorted(changed) != sorted(expected):
        raise ValueError(f"Expected changed compiler options for {expected}, found {changed}")


@dataclass
class Probe:
    log: str
    decisions: dict
    observed: dict
    methods: dict

    def evidence(self, key, name):
        return self.decisions[key], self.observed[key.split("|")[0].lower()].get(name)



def reset_evidence(project):
    for folder in ("src", "generated-links"):
        if (project / folder).exists():
            shutil.rmtree(project / folder)
    for result in ("matrix.json", "incremental-report.txt", "strict.log"):
        (project / result).unlink(missing_ok=True)
    for name in STAGES:
        (project / f"{name}.log").unlink(missing_ok=True)
        for module in MODULES:
            for ext in ("txt", "bytecode"):
                (project / f"{name}-{module}.{ext}").unlink(missing_ok=True)


def failure_traces(project, error):
    expected, actual = [], [str(error)]
    for name in STAGES:
        for module in MODULES:
            result = project / f"{name}-{module}.txt"
            if result.is_file():
                traces = expected if module.endswith("Original") else actual
                traces.append(f"{result.name}\n{result.read_text()}")
    return "\n".join(expected) or "All registry checks pass", "\n".join(actual)


def prepare(project, registry, kotlin):
    project.mkdir(parents=True, exist_ok=True)
    reset_evidence(project)
    for name in MODULES:
        (project / name).mkdir(exist_ok=True)
    settings = (ROOT / "integration/settings.gradle.kts").read_text().split("rootProject.name")[0]
    modules = ", ".join(json.dumps(m) for m in MODULES)
    (project / "settings.gradle.kts").write_text(settings + f'rootProject.name = "coverage"\ninclude({modules})\n')
    shutil.copyfile(ROOT / "integration/gradle.properties", project / "gradle.properties")
    shutil.copyfile(BASE / "build.gradle.kts", project / "build.gradle.kts")
    data = project / "src"
    (data / "common").mkdir(parents=True, exist_ok=True)
    for path in BASE.glob("*.kt"):
        shutil.copyfile(path, data / "common" / path.name)
    files = {}
    for api in APIS:
        code, cases = generate(api, registry, kotlin)
        filename = api.title() + "Operations.kt"
        folder = data / api.lower()
        folder.mkdir(exist_ok=True)
        (folder / filename).write_text(code)
        files[filename] = cases
    return files


def gradle(project, kotlin, tag, epoch, strict=False, clean=False):
    (project / "src/common/Edit.kt").write_text(f"package specimen\nconst val EPOCH = {epoch}\n")
    tasks = [":" + m + (":compileKotlin" if strict else ":writeClasspath") for m in MODULES
             if not strict or not m.endswith("Original")]
    cmd = ["./gradlew", "-p", str(project), f"-Pcompiler={kotlin}", "--console=plain", "--info",
           "--continue", "--no-build-cache", "--no-parallel", "--max-workers=2"]
    disabled = disabled_options(tag)
    if disabled:
        cmd.append("-Pdisabled=" + ",".join(disabled))
    if strict:
        cmd.append("-Ppolicy=STRICT")
    if clean:
        cmd.append("clean")
    path = project / f"{tag}.log"
    with path.open("w") as log:
        process = subprocess.run(cmd + tasks, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
    if bool(process.returncode) != strict:
        raise RuntimeError(f"Unexpected Gradle exit {process.returncode} in {path}")
    return path.read_text()


def classpath(project, module, kotlin):
    cp = (project / module / "build/classpath.txt").read_text().split(os.pathsep)
    paths = [Path(p) for p in cp]
    jars = {entry.name for entry in paths if entry.suffix == ".jar"}
    required = {f"kotlin-stdlib-{kotlin}.jar"}
    if module.startswith("lite"):
        required.update(("kotlinx.reflect.lite-1.2.0-RC.jar", f"kotlin-metadata-jvm-{kotlin}.jar"))
    if module == "kotlinOriginal":
        required.add(f"kotlin-reflect-{kotlin}.jar")
    if not module.endswith("Original"):
        adapters = ["core", "runtime"] + ([] if module == "kotlin" else [module])
        required.update(f"reflekt-{name}-2.0.0-SNAPSHOT.jar" for name in adapters)
    actual = {name for name in jars if name.startswith(("reflekt-", "kotlin-stdlib-", "kotlin-reflect-",
                                                        "kotlinx.reflect.lite-", "kotlin-metadata-jvm-"))}
    if required != actual:
        raise ValueError(f"{module} classpath expected {required}, found {actual}")
    return paths


def execute(project, module, tag, paths, epoch, expected):
    cp = os.pathsep.join(map(str, paths))
    api = module.removesuffix("Original").title()
    cmd = ["java", "-Xverify:all", "-cp", cp, f"specimen.{api}OperationsKt"]
    path = project / f"{tag}-{module}.txt"
    with path.open("w") as output:
        subprocess.run(cmd, check=True, stdout=output)
    return observations(path.read_text(), epoch, expected)


def bytecode(project, module, tag, epoch):
    api = module.removesuffix("Original").title()
    path = project / module / f"build/classes/kotlin/main/specimen/{api}OperationsKt.class"
    listing = subprocess.check_output(["javap", "-c", "-p", str(path)], text=True)
    (project / f"{tag}-{module}.bytecode").write_text(listing)
    pattern = r"(?ms)^  private static final java.lang.Object (\w+)\([^\n]*?\n(.*?)\n\n"
    methods = {}
    for name, body in re.findall(pattern, listing):
        marker = "specimen/ObserveKt.observe:"
        if name.startswith(api.lower() + "_"):
            if body.count(marker) != 1 or not re.search(rf"bipush\s+{epoch}[ \t]*\n.*{marker}", body):
                raise ValueError(f"{module} {name} lost its receiver or edit")
            methods[name] = body.split(marker)[1]
    return methods


def check_ic(report):
    sections = re.split(r"(?m)^Task ':(\w+):compileKotlin' finished in", report)
    compiled = dict(zip(sections[1::2], sections[2::2]))
    if len(sections[1::2]) != len(MODULES) or set(compiled) != set(MODULES):
        raise ValueError(f"Missing compilation report {compiled.keys()}")
    for module, text in compiled.items():
        api = module.removesuffix("Original").title()
        if ("Incremental compilation completed" not in text or "Non-incremental compilation" in text
                or re.findall(r"Total compiler iteration: (\d+)", text) != ["2"]
                or f"{api}Operations.kt <- dirty member specimen#EPOCH" not in text):
            raise ValueError(f"{module} did not recompile the operations incrementally")


def probe(project, kotlin, tag, epoch, files, registry, rows, dependencies):
    reports = project / "build/reports/kotlin-build"
    before = set(reports.glob("*.txt"))
    log = gradle(project, kotlin, tag, epoch, clean=tag in ("baseline", "clean"))
    if tag in CONTROLS:
        verify_control(log)
    if tag == "incremental":
        (report,) = set(reports.glob("*.txt")) - before
        shutil.copyfile(report, project / "incremental-report.txt")
        check_ic(report.read_text())
    decisions = verify_report(log, files, registry, incremental=tag == "incremental")
    observed, methods = {}, {}
    for module in MODULES:
        api = module.removesuffix("Original").upper()
        expected = {test_id(k) for k, spec in registry.items() if k.startswith(api + "|") and spec["path"] != "Platform"}
        cp = classpath(project, module, kotlin)
        dependencies[module] = [p for p in cp if p.is_file()]
        observed[module] = execute(project, module, tag, cp, epoch, expected)
        methods[module] = bytecode(project, module, tag, epoch)
    for key, row in rows.items():
        name, cells = row["id"], row["cells"]
        module = key.split("|")[0].lower()
        site, _ = decisions[key]
        cells["recognition"] = cell("passed", site)
        original = module + "Original"
        try:
            bytecode_check(row, methods[module][name], methods.get(original, {}).get(name, ""))
        except (ValueError, KeyError) as error:
            cells["bytecode"] = cell("failed", str(error))
            raise
        cells["bytecode"] = cell("passed", f"{module} {name} verified with -Xverify:all")
        if row["path"] == "Platform":
            continue
        actual = observed[module][name]
        expected = "true" if module == "dsl" else observed[original][name]
        if actual.startswith("ERROR ") or actual != expected:
            details = f"{tag} {name} expected {expected}, found {actual}"
            cells["positive"] = cell("failed", details)
            raise ValueError(details)
        if key == CONTEXT and actual != "[label]":
            raise ProbeFailure(name, "positive", f"Expected a named context parameter, got {actual}")
        cells["positive"] = cell("passed", f"{tag}-{module}.txt {actual}")
        cells["negative"] = cell("passed", "Throwing receiver evaluated exactly once")
        cells["adapter"] = cell("passed", f"Isolated {module} JVM on Kotlin {kotlin}")
        if module != "dsl":
            cells["differential"] = cell("passed", f"{tag}-{original}.txt {expected}")
    return Probe(log, decisions, observed, methods)


def save_links(project, tag):
    # The next control overwrites classes and a failed STRICT compilation can delete them.
    for api in APIS:
        module = api.lower()
        compiled = project / module / "build/classes/kotlin/main"
        if not any(compiled.rglob("*.class")):
            raise ValueError(f"No {module} JVM classes for {tag}")
        shutil.copytree(compiled, project / "generated-links" / tag / module)


def verify(project, kotlin, files, registry, rows, dependencies, history):
    def trial(tag, epoch):
        history.append(stage(tag, epoch))
        result = probe(project, kotlin, tag, epoch, files, registry, rows, dependencies)
        save_links(project, tag)
        return result

    initial = trial("baseline", 11)
    edited = trial("incremental", 23)
    clean = trial("clean", 23)
    for key, row in rows.items():
        name, module = row["id"], key.split("|")[0].lower()
        if (edited.evidence(key, name) != clean.evidence(key, name)
                or edited.methods[module][name] != clean.methods[module][name]):
            row["cells"]["incremental"] = cell("failed", "IC and clean differ")
            raise ValueError(f"IC and clean differ in {name}")
        row["cells"]["incremental"] = cell("passed", "EPOCH 11 to 23, same decisions, output and method bytecode")
    for tag in CONTROLS:
        control = trial(tag, 23)
        for key, row in rows.items():
            name = row["id"]
            same_control(name, tag, clean.evidence(key, name), control.evidence(key, name))
        print(f"Matched {len(rows)} registry decisions and results on {kotlin} with {tag}")
    for row in rows.values():
        row["cells"]["controls"] = cell("passed", ", ".join(CONTROLS))
    history.append(stage("strict", 23))
    strict = gradle(project, kotlin, "strict", 23, strict=True)
    if any(line.startswith("e: ") and "Reflekt STRICT:" not in line for line in strict.splitlines()):
        raise ValueError("Unexpected STRICT compilation errors")
    for run in (initial, edited, clean):
        require_same("STRICT vs REPORT", Counter(diagnostics(run.log, "REPORT")), Counter(diagnostics(strict, "STRICT")))
    for key, row in rows.items():
        reason = clean.decisions[key][1]
        row["cells"]["diagnostic"] = cell("passed", reason or "No risk at the observed site")
        if row["path"] == "Platform":
            row["cells"]["negative"] = cell("passed", "STRICT rejected the original call")
    no_gaps(rows, registry)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--kotlin", choices=VERSIONS)
    source.add_argument("--replay", type=Path)
    args = parser.parse_args()
    saved = None
    if args.replay:
        saved = json.loads(args.replay.read_text(encoding="utf-8"))
        subprocess.run(["./gradlew", "publishAllPublicationsToFixtureRepository", ":reflekt-compiler:operationTable"],
                       cwd=ROOT, check=True)
    kotlin = saved["kotlin"] if saved else args.kotlin
    project = ROOT / "build" / f"operations-{kotlin}"
    capabilities = ROOT / "compiler/build/capabilities"
    registry = inventory(capabilities / f"operations-{kotlin}.tsv", kotlin)
    check_table((capabilities / "operations.html").read_text(), registry)
    files = prepare(project, registry, kotlin)
    if saved:
        shutil.copytree(args.replay.parent / "fixture", project / "src", dirs_exist_ok=True)
    rows, dependencies, history = matrix(registry), {}, []
    try:
        verify(project, kotlin, files, registry, rows, dependencies, history)
    except Exception as error:
        if isinstance(error, ProbeFailure):
            mark_failed(rows, error)
        failures = ROOT / "build/operation-failures"
        failures.mkdir(parents=True, exist_ok=True)
        destination = Path(tempfile.mkdtemp(prefix=f"operations-{kotlin}-", dir=failures))
        expected, actual = failure_traces(project, error)
        record(destination, fixture=project / "src", seed=0, kotlin=kotlin, passes=history[-1]["passes"],
               classpath=[p for cp in dependencies.values() for p in cp],
               edits=history, expected=expected, actual=actual,
               command=["python3", "integration/operation_coverage.py", "--replay", "{manifest}"])
        raise
    finally:
        (project / "matrix.json").write_text(json.dumps(list(rows.values()), indent=2) + "\n")
    print(f"Verified {len(rows)} registry entries on Kotlin {kotlin}")


if __name__ == "__main__":
    main()
