"""One source edit per scenario. Keep all K2 rounds and application snapshots for replay."""
import os
from pathlib import Path
import re
import shutil
from tempfile import TemporaryDirectory

from compiler_mutation.plan import ROOT
from compiler_mutation.runner import JVM, SampleError


NAME = "java-history"
RETENTION = "retention-history"
HEADER = "header-history"
NAMES = {NAME, RETENTION, HEADER}
HEADER_OLD = "header|previous:1|Desk:[]"
HEADER_NEW = "header|current:1|Desk:[region]"
RETAINED = "retention|current:1|1"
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
RETENTION_SOURCES = {
    "Ancestor.kt": SOURCES["Ancestor.kt"],
    "sample/Bridge.java": SOURCES["sample/Bridge.java"],
    "Model.kt": FIXTURES / "TaggedModel.kt",
    "Canary.kt": FIXTURES / "RetentionCanary.kt",
    "Query.kt": FIXTURES / "RetentionQuery.kt",
}
HEADER_SOURCES = RETENTION_SOURCES | {
    "Model.kt": FIXTURES / "DirectoryBase.kt",
    "Nodes.kt": FIXTURES / "DirectoryNodes.kt",
    "Query.kt": FIXTURES / "DirectoryQuery.kt",
}


def run(cp, path, plugin, launch, controls, register, profile):
    with TemporaryDirectory(dir=path) as tmp:
        work = Path(tmp).resolve()
        src = work / "src"
        (src / "sample").mkdir(parents=True)
        sources = {NAME: SOURCES, RETENTION: RETENTION_SOURCES, HEADER: HEADER_SOURCES}[profile]
        for dest, source in sources.items():
            shutil.copyfile(source, src / dest)
        ancestor = src / "Ancestor.kt"
        marker = "@Retention(AnnotationRetention.BINARY) annotation class Tag\n" if profile == RETENTION else ""
        if profile == HEADER:
            marker = "annotation class Region\n"
        ancestor.write_text(ancestor.read_text() + "\n" + marker + 'const val HISTORY = "previous"\n')
        driver = os.pathsep.join([cp["compiler"], str(controls / "history-driver")])
        for phase in PHASES:
            if phase == "HistoryEdit":
                edited = ancestor.read_text().replace("previous", "current")
                if profile == RETENTION:
                    edited = edited.replace("AnnotationRetention.BINARY", "AnnotationRetention.RUNTIME")
                if profile == HEADER:
                    edited = edited.replace("annotation class Region", "annotation class Region(val code: Location = Location.EU)")
                ancestor.write_text(edited)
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


def validate(logs, value, sample, plugin, name=NAME):
    retention = name == RETENTION
    old, new = {
        NAME: (OLD, NEW), RETENTION: ("retention|previous:1|0", RETAINED), HEADER: (HEADER_OLD, HEADER_NEW),
    }[name]
    if (sample(logs["initial"], old) != old or sample(logs["clean"], new) != new
            or not value.startswith(new.rpartition("|")[0] + "|")):
        raise SampleError("Invalid history controls or stale canary")
    phases = split(logs)
    if name == HEADER:
        fresh = "false [Ancestor.kt, Canary.kt, Model.kt, Nodes.kt, Query.kt] OK"
        refreshed = r"true \[Ancestor\.kt, Canary\.kt, Model\.kt(?:, Nodes\.kt)?(?:, Query\.kt)?\] OK"
    elif retention:
        fresh = "false [Ancestor.kt, Canary.kt, Model.kt, Query.kt] OK"
        refreshed = r"true \[Ancestor\.kt, Canary\.kt, Model\.kt(?:, Query\.kt)?\] OK"
    else:
        fresh = "false [Ancestor.kt, Canary.kt, IndexedLeaf.kt, LiteralLeaf.kt, Query.kt] OK"
        refreshed = r"true \[Ancestor\.kt, Canary\.kt(?:, IndexedLeaf\.kt)?(?:, Query\.kt)?\] OK"
    steps = {key: re.findall(r"^IC-STEP: (.+)$", text, re.M) for key, text in phases.items()}
    if (steps["History"] != [fresh] or steps["HistoryClean"] != [fresh]
            or steps["HistoryEdit"] != ["true [Ancestor.kt] OK"]
            or len(steps["HistoryRefresh"]) != 1
            or not re.fullmatch(refreshed, steps["HistoryRefresh"][0])
            or "IC-MSG: Incremental compilation completed" not in phases["HistoryRefresh"]
            or "/Canary.kt is marked dirty: dirty member sample#HISTORY\n" not in phases["HistoryRefresh"]):
        raise SampleError(f"Unexpected incremental compilation history: {steps}")
    if name == HEADER:
        refresh = phases["HistoryRefresh"]
        if ("IC-MSG: Process SignatureChanged(fqName = sample.Region)\n" not in refresh
                or "/Model.kt is marked dirty: dirty member sample#Region\n" not in refresh
                or value not in (HEADER_NEW, "header|current:1|Desk:[]")):
            raise SampleError("Inconsistent header edit")
        for source in ("Nodes.kt", "Query.kt"):
            rebuilt = source in steps["HistoryRefresh"][0]
            lookup = f"/{source} is marked dirty: dirty member sample#Region\n"
            if (rebuilt != (lookup in refresh) or (rebuilt and not plugin)
                    or (plugin and value == HEADER_NEW and not rebuilt)):
                raise SampleError(f"Inconsistent header invalidation for {source}")
    elif retention:
        refresh = phases["HistoryRefresh"]
        rebuilt = "Query.kt" in steps["HistoryRefresh"][0]
        if ("IC-MSG: Process SignatureChanged(fqName = sample.Tag)\n" not in refresh
                or "/Model.kt is marked dirty: dirty member sample#Tag\n" not in refresh
                or rebuilt != ("/Query.kt is marked dirty: dirty member sample#Tag\n" in refresh)
                or (rebuilt and not plugin) or (plugin and value == new and not rebuilt)
                or not re.fullmatch(r"retention\|current:1\|[0-9]+", value)):
            raise SampleError("Inconsistent retention invalidation")
    elif plugin:
        for source in ("IndexedLeaf.kt", "Query.kt"):
            lookup = f"/{source} is marked dirty: dirty member sample.Ancestor#<SAM-CONSTRUCTOR>\n"
            rebuilt = source in steps["HistoryRefresh"][0]
            if (value == NEW and not rebuilt) or rebuilt != (lookup in phases["HistoryRefresh"]):
                raise SampleError(f"Inconsistent ancestor invalidation for {source}")
    return phases
