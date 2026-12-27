"""Distinguish ordinary calls and user overloads from JVM and Lite reflection risks."""
import argparse
from collections import Counter
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from decision_trace import read_trace
from mode_diagnostics import compare_modes, diagnostics, require_same
from replay import ROOT

JAVA_CALLS = Counter("""
canAccess trySetAccessible setAccessible setAccessible getName getName invoke forName
getDeclaredConstructor newInstance getDeclaredMethod getDeclaredField get set getDeclaredMethod invoke
""".split())

# Foreign.kt discards uses++ but consumes ++uses, so the latter requires a second getter.
ACCESSES = ((13, 5, "get"), (13, 5, "set"), (14, 13, "get"), (14, 13, "set"), (14, 13, "get #2"))
CALL_SUSPEND = "(Lkotlinx/reflect/lite/KCallable;[Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"


def check_lite_risks(rows, report):
    unknown = [(row.file, row.line, row.column, row.operation.split("|")[1])
               for row in rows if row.operation.split("|")[4] == "copy"]
    if unknown != [("Real.kt", 35, 22, "kotlinx.reflect.lite.KTypeProjection")]:
        raise AssertionError(f"Unexpected unregistered Lite call: {unknown}")
    sites = Counter((row.file, row.line, row.column, row.operation.split("|")[3])
                    for row in rows if row.operation.split("|")[4] == "uses")
    expected = Counter(("Foreign.kt", line, column, label.split()[0].upper()) for line, column, label in ACCESSES)
    require_same("Compound property accesses", expected, sites)
    labels = Counter((line, column, reason.rsplit(", ", 1)[-1])
                     for _, line, column, name, reason in diagnostics(report, "REPORT") if name == "uses")
    require_same("Compound property diagnostics", Counter(ACCESSES), labels)


def run(project, version, out, sample, mode):
    path = out / f"{sample}-{mode}.log"
    # Recompile the consumer against the same binary overload in all three modes.
    command = [ROOT / "gradlew", "-p", project, f"-Pcompiler={version}", f"-Ppolicy={mode}",
               f"-Psample={sample}", "--info", "--console=plain", "--no-build-cache", ":clean", ":run"]
    with path.open("w") as log:
        process = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
    log = path.read_text()
    reject = sample == "Real" and mode == "STRICT"
    errors = [line for line in log.splitlines() if line.startswith("e: ")]
    if bool(process.returncode) != reject or any("Reflekt STRICT:" not in error for error in errors):
        raise AssertionError(f"Unexpected result in {path}\n{log[-1800:]}")
    if not reject:
        expected = "ordinary [wrapped, wrapped, wrapped, wrapped, wrapped]" if sample == "Plain" else "reflection checked"
        if log.splitlines().count(expected) != 1:
            raise AssertionError(f"Missing execution of {sample} in {path}")
        if sample == "Plain":
            listing = subprocess.check_output(
                ["javap", "-c", "-p", project / "build/classes/kotlin/main/probe/PlainKt.class"], text=True)
            for owner in ("SourceExtensionsKt", "LibraryExtensionsKt"):
                if f"kotlinx/reflect/lite/full/{owner}.callSuspend:{CALL_SUSPEND}" not in listing:
                    raise AssertionError(f"Expected a direct call to {owner}.callSuspend in {path}")
    if mode != "REPORT" and ("Reflekt decision " in log or "Reflekt compilation report:" in log):
        raise AssertionError(f"Unexpected trace in {path}")
    if (sample == "Plain" or mode == "HYBRID") and re.search(r"(?m)^[iew]: .*Reflekt (HYBRID|REPORT|STRICT):", log):
        raise AssertionError(f"Unexpected risk in {path}")
    return log


def verify(version):
    out = ROOT / "build" / f"recognition-results-{version}"
    out.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(prefix="recognition-", dir=ROOT / "build") as directory:
        project = Path(directory)
        shutil.copytree(Path(__file__).with_suffix(""), project, dirs_exist_ok=True)
        settings = (ROOT / "integration/settings.gradle.kts").read_text().split("rootProject.name")[0]
        (project / "settings.gradle.kts").write_text(settings + 'rootProject.name = "recognition"\ninclude(":legacy")\n')
        shutil.copyfile(ROOT / "integration/gradle.properties", project / "gradle.properties")
        for sample in ("Plain", "Real"):
            logs = {mode: run(project, version, out, sample, mode) for mode in ("HYBRID", "REPORT", "STRICT")}
            rows = read_trace(logs["REPORT"])
            actual = Counter((row.operation.split("|")[0], row.operation.split("|")[4], row.route, row.risk)
                             for row in rows)
            expected = Counter({("KOTLIN", "get", "Standard", False): 2})
            if sample == "Real":
                expected = Counter({("JAVA", name, "Unsupported", True): count for name, count in JAVA_CALLS.items()})
                for name in ("external", "unrelated", "staticApi", "inheritedApi", "valueOf", "copy"):
                    expected["LITE", name, "Unsupported", True] = 1
                expected["LITE", "uses", "Unsupported", True] = len(ACCESSES)
                compare_modes(logs["REPORT"], logs["STRICT"])
                check_lite_risks(rows, logs["REPORT"])
            require_same(f"{sample} decisions", expected, actual)
    print(f"Kotlin {version} matched {sum(JAVA_CALLS.values())} Java reflection risks in REPORT and STRICT")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlin", choices=("2.4.21", "2.5.0"), default="2.5.0")
    verify(parser.parse_args().kotlin)
