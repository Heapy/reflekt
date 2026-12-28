"""An edit behind an unchanged Java source. Keep all K2 rounds and application snapshots for replay."""
import os
from pathlib import Path
import re
import shutil
from tempfile import TemporaryDirectory

from compiler_mutation.plan import ROOT
from compiler_mutation.runner import JVM, SampleError


NAME = "java-history"
PHASES = ("History", "HistoryEdit", "HistoryClean")
RUNTIME = dict(initial="History", clean="HistoryClean", application="HistoryEdit")
OLD = "history|previous:4|[equals, hashCode, previous, toString]/[equals, hashCode, previous, toString]/null"
NEW = "history|current:4|[current, equals, hashCode, toString]/[current, equals, hashCode, toString]/17"
FIXTURES = ROOT / "integration/compiler_oracles"
CONSUMER = ROOT / "integration/mutation/consumer/src/main"
SOURCES = {
    **{f"{n}.kt": CONSUMER / f"kotlin/{n}.kt" for n in ("Ancestor", "IndexedLeaf", "LiteralLeaf")},
    "sample/Bridge.java": CONSUMER / "java/sample/Bridge.java",
    "Query.kt": FIXTURES / "HistoryQuery.kt",
    "Canary.kt": FIXTURES / "Canary.kt",
}


def run(cp, path, plugin, launch, controls, register):
    with TemporaryDirectory(dir=path) as tmp:
        work = Path(tmp).resolve()
        src = work / "src"
        (src / "sample").mkdir(parents=True)
        for dest, source in SOURCES.items():
            shutil.copyfile(source, src / dest)
        ancestor = src / "Ancestor.kt"
        ancestor.write_text(ancestor.read_text() + '\nconst val HISTORY = "previous"\n')
        driver = os.pathsep.join([cp["compiler"], str(controls / "history-driver")])
        for phase in PHASES:
            if phase == "HistoryEdit":
                ancestor.write_text(ancestor.read_text().replace("previous", "current"))
            target = work / ("clean" if phase == "HistoryClean" else "build") / "classes"
            args = [*JVM, "-Xmx1536m", "-cp", driver, "HistoryKt", work, phase,
                    "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xverify-ir=error",
                    "-classpath", os.pathsep.join([cp["full"], str(target), cp["runtime"]])]
            if plugin:
                args.append(f"-Xplugin={plugin}")
                for value in ("mode=REPORT", "rewriteReflection=true", "jvmIndex=true", "traceDecisions=true",
                              "indexIncludes=sample.IndexedLeaf"):
                    args.extend(["-P", "plugin:io.heapy.reflekt:" + value])
            code = launch(args, path / f"{phase}.log", 90)
            if code:
                return dict(status="compiler_error", exit=code, unit=phase)
            # Never feed service registrations or copied artifacts back into the incremental compiler.
            saved = shutil.copytree(target, path / "classes" / phase)
            if plugin:
                register(saved)
    for name, phase in RUNTIME.items():
        paths = [str(path / "classes" / phase), cp["runtime"]]
        if not plugin:
            paths.append(cp["full"])
        code = launch([*JVM, "-Xverify:all", "-Xmx512m", "-cp", os.pathsep.join(paths), "query.QueryKt"],
                      path / f"{name}.log", 30)
        if code:
            return dict(status="application_error", exit=code)
    return None


def split(logs):
    # K2 creates a new plugin loader for the refresh. Preserve each iteration's markers independently.
    edit, changed, refresh = logs["HistoryEdit"].partition("IC-MSG: Process MembersChanged(fqName = sample.Ancestor,")
    if not changed:
        raise SampleError("The history did not change Ancestor members")
    return dict(History=logs["History"], HistoryEdit=edit, HistoryRefresh=changed + refresh,
                HistoryClean=logs["HistoryClean"])


def validate(logs, value, sample, plugin):
    if (sample(logs["initial"], OLD) != OLD or sample(logs["clean"], NEW) != NEW
            or not value.startswith("history|current:4|")):
        raise SampleError("Invalid history controls or stale canary")
    phases = split(logs)
    fresh = "false [Ancestor.kt, Canary.kt, IndexedLeaf.kt, LiteralLeaf.kt, Query.kt] OK"
    steps = {key: re.findall(r"^IC-STEP: (.+)$", text, re.M) for key, text in phases.items()}
    if (steps["History"] != [fresh] or steps["HistoryClean"] != [fresh]
            or steps["HistoryEdit"] != ["true [Ancestor.kt] OK"]
            or len(steps["HistoryRefresh"]) != 1
            or not re.fullmatch(r"true \[Ancestor\.kt, Canary\.kt(?:, IndexedLeaf\.kt)?(?:, Query\.kt)?\] OK",
                                steps["HistoryRefresh"][0])
            or "IC-MSG: Incremental compilation completed" not in phases["HistoryRefresh"]
            or "/Canary.kt is marked dirty: dirty member sample#HISTORY\n" not in phases["HistoryRefresh"]):
        raise SampleError(f"Unexpected incremental compilation history: {steps}")
    if plugin:
        for source in ("IndexedLeaf.kt", "Query.kt"):
            lookup = f"/{source} is marked dirty: dirty member sample.Ancestor#<SAM-CONSTRUCTOR>\n"
            rebuilt = source in steps["HistoryRefresh"][0]
            if (value == NEW and not rebuilt) or rebuilt != (lookup in phases["HistoryRefresh"]):
                raise SampleError(f"Inconsistent ancestor invalidation for {source}")
    return phases
