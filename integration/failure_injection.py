"""Change service descriptors and providers only after compilation. Run every case in a fresh JVM."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile

from decision_trace import read_trace
from mode_diagnostics import diagnostics, require_same
from replay import ROOT

FIXTURE = Path(__file__).with_name("failures")
SERVICE = "META-INF/services/io.heapy.reflekt.index.ReflektIndex"
SCENARIOS = ("normal", "duplicate", "missingService", "missingProvider", "staleDirectory", "staleFile",
             "partialJar", "optional", "fail", "recursive", "initializer")
POLICIES = ("HYBRID", "REPORT", "STRICT")


def current_format():
    path = ROOT / "gradle/generated-index-abi.tsv"
    return int([line for line in path.read_text().splitlines() if line and not line.startswith("#")][-1].split("\t")[0])


def descriptor(names, case):
    if case not in SCENARIOS:
        raise ValueError(f"Unknown scenario {case}")
    if (not names or len(set(names)) != len(names)
            or any(not name.startswith("io.heapy.reflekt.generated.") for name in names)):
        raise ValueError(f"Expected generated directories, found {names}")
    providers = [*names, "injected.Manual"]
    if case == "missingService":
        return None
    if case == "missingProvider":
        providers.append("injected.Absent")
    if case == "duplicate":
        providers *= 2
    return ("\n".join(providers) + "\n").encode()


def inject(original, case, target):
    removed = []
    with ZipFile(original) as before, ZipFile(target, "w") as after:
        service = descriptor(before.read(SERVICE).decode().splitlines(), case)
        for part in before.infolist():
            name = part.filename
            value = before.read(part)
            if name == SERVICE:
                if service is not None:
                    after.writestr(part, service)
            elif (case == "partialJar" and re.fullmatch(r"injected/ReflektIndex_[0-9a-f]{24}\.class", name)
                  and b"injected/Detached" in value):
                removed.append(name)
            else:
                after.writestr(part, value)
    if len(removed) != int(case == "partialJar"):
        raise ValueError(f"Unexpected provider removal {removed}")
    return removed


def run_cases(folder, policy, kotlin):
    output = folder / policy
    output.mkdir(exist_ok=True)
    bundle = folder / "build/bundle"
    original = bundle / "failures.jar"
    dependencies = sorted(path for path in bundle.glob("*.jar") if path != original)
    expected = {"reflekt-core", "reflekt-runtime", "reflekt-dsl", "kotlin-stdlib", "annotations"}
    if ({re.split("-[0-9]", p.name, maxsplit=1)[0] for p in dependencies} != expected
            or len(dependencies) != len(expected) or not (bundle / f"kotlin-stdlib-{kotlin}.jar").is_file()):
        raise ValueError(f"Unexpected application classpath: {dependencies}")
    evidence = {}
    for case in SCENARIOS:
        target = output / f"{case}.jar"
        removed = inject(original, case, target)
        cp = os.pathsep.join(map(str, [target, *dependencies]))
        cmd = ["java", "-Xverify:all", f"-Dscenario={case}", f"-Dformat={current_format()}", "-cp", cp, "injected.MainKt"]
        result = subprocess.run(cmd, text=True, capture_output=True, timeout=30)
        (output / f"{case}.txt").write_text(result.stdout + result.stderr)
        if result.returncode or result.stdout.splitlines() != [f"observed {case}"]:
            raise ValueError(f"{policy}/{case} failed: {result.stdout}\n{result.stderr}")
        if case == "optional" and "Reflekt skipped injected.Unavailable" not in result.stderr:
            raise ValueError(f"Missing optional type warning: {result.stderr}")
        evidence[case] = dict(removed=removed, observed=result.stdout.strip())
    return evidence


def compile_case(folder, policy, kotlin, dynamic):
    cmd = ["./gradlew", "-p", str(folder), f"-Pcompiler={kotlin}", f"-Ppolicy={policy}", "--info",
           "--console=plain", "--no-build-cache", "clean", "bundle"]
    if dynamic:
        cmd.append("-Prisk")
    path = folder / (policy + ("-dynamic" if dynamic else "-safe") + ".log")
    with path.open("w") as log:
        process = subprocess.run(cmd, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
    log = path.read_text()
    reject = policy == "STRICT" and dynamic
    errors = [line for line in log.splitlines() if line.startswith("e: ")]
    if bool(process.returncode) != reject or any("Reflekt STRICT:" not in item for item in errors):
        raise ValueError(f"{path} expected rejection={reject}, exit {process.returncode}\n{log[-1800:]}")
    if policy == "REPORT":
        traces = read_trace(log)
        counts = Counter((item.file, item.operation.split("|")[4], item.route, item.risk) for item in traces)
        expected = Counter({("Main.kt", "findClass", "Indexed", False): 4,
                            ("Main.kt", "createInstance", "Direct", False): 2})
        if dynamic:
            expected["Dynamic.kt", "members", "Indexed", True] = 1
        require_same("Failure fixture decisions", expected, counts)
    elif "Reflekt compilation report:" in log or "Reflekt decision " in log:
        raise ValueError(f"Unexpected report in {path}")
    if dynamic and policy != "HYBRID":
        sites = diagnostics(log, policy)
        if (len(sites) != 1 or not sites[0][0].endswith("Dynamic.kt")
                or sites[0][3:] != ("members", "indexed operation may require JVM fallback")):
            raise ValueError(f"Expected one risky dynamic member operation in {path}: {sites}")
        return sites
    if re.search(r"(?m)^[iew]: .*Reflekt (REPORT|STRICT):", log):
        raise ValueError(f"Unexpected risk in {path}")
    return []


def verify(kotlin):
    folder = ROOT / f"build/failures-{kotlin}"
    folder.mkdir(exist_ok=True, parents=True)
    (folder / "outcomes.json").unlink(missing_ok=True)
    for policy in POLICIES:
        for suffix in ("-safe.log", "-dynamic.log"):
            (folder / (policy + suffix)).unlink(missing_ok=True)
    for name in ("src", "risk", "external/src", *POLICIES):
        target = folder / name
        if target.exists():
            shutil.rmtree(target)
    shutil.copytree(FIXTURE, folder, dirs_exist_ok=True)
    settings = (ROOT / "integration/settings.gradle.kts").read_text().split("rootProject.name")[0]
    (folder / "settings.gradle.kts").write_text(settings + 'rootProject.name = "failures"\ninclude(":external")\n')
    shutil.copyfile(ROOT / "integration/gradle.properties", folder / "gradle.properties")
    outcomes = {}
    for mode in POLICIES:
        compile_case(folder, mode, kotlin, False)
        checked = run_cases(folder, mode, kotlin)
        sites = compile_case(folder, mode, kotlin, True)
        outcomes[mode] = dict(cases=checked, dynamic=sites)
        print(f"{kotlin} {mode} observed {len(checked)} isolated scenarios and {len(sites)} risky sites")
    if outcomes["STRICT"]["dynamic"] != outcomes["REPORT"]["dynamic"]:
        raise ValueError("Dynamic member decisions disagree between STRICT and REPORT")
    if any(data["cases"] != outcomes["HYBRID"]["cases"] for data in outcomes.values()):
        raise ValueError("Changing policy affected runtime failures")
    (folder / "outcomes.json").write_text(json.dumps(outcomes, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", required=True, choices=("2.4.21", "2.5.0"))
    verify(parser.parse_args().kotlin)
