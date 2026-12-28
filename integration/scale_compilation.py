"""Verify the Kotlin compiler and source set used by a scale build."""
import re

SAMPLE = "scale/src/main/kotlin/Sample.kt"


def source_inventory(project, engine):
    adapter = "lite" if engine in ("lite", "reflektLite") else "full"
    return [file.relative_to(project).as_posix() for group in ("main", adapter)
            for file in (project / "scale/src" / group).rglob("*.kt")]


def daemon_sources(report, project, engine):
    # DAEMON omits the clean iteration rows. Both the module mapping and emitted classes
    # list their source files, including repeated use of one source by multiple classes.
    iterations = re.findall(r"^  Total compiler iteration: (\d+)$", report, re.MULTILINE)
    outputs = re.findall(r"^  Output:\n([^\n]+)\nSources:\n((?:[^\n]+\.kt\n)+)", report, re.MULTILINE)
    if (set(iterations) != {"1"} or len(outputs) != report.count("\n  Output:\n")
            or len(outputs) != report.count("\nSources:\n") or len(outputs) != len({name for name, _ in outputs})):
        raise ValueError("Missing or repeated Kotlin daemon outputs or compilation rounds")
    prefix = f"{project}/scale/build/{engine}/classes/kotlin/main/"
    classes, modules = set(), []
    for name, block in outputs:
        paths = block.splitlines()
        if not all(path.startswith(f"{project}/scale/src/") for path in paths):
            raise ValueError(f"Unattributed Kotlin daemon sources for {name}")
        sources = [line.removeprefix(f"{project}/") for line in paths]
        if not name.startswith(prefix) or len(sources) != len(set(sources)):
            raise ValueError(f"Unexpected output path or repeated source for {name}")
        if name.endswith(".kotlin_module"):
            modules.append(sorted(sources))
        elif name.endswith(".class"):
            classes.update(sources)
        else:
            raise ValueError(f"Unexpected Kotlin output {name}")
    if not classes or modules != [sorted(classes)]:
        raise ValueError("Kotlin daemon class and module sources disagree")
    return modules[0]


def compilation(report, kotlin, inventory, clean, *, engine="full", daemon_project=None):
    """Check the compiler that actually ran and the complete file set, including duplicate iterations."""
    report = report.replace("\\", "/")
    classpaths = re.findall(r"^  \[KOTLIN] Kotlin compiler classpath: (.+)$", report, re.MULTILINE)
    versions = re.findall(r"/kotlin-compiler-embeddable-([^\s/:;]+)\.jar(?:$|[:;])", "\n".join(classpaths))
    strategy = re.findall(r"^  Finished executing kotlin compiler using (\S+) strategy$", report, re.MULTILINE)
    expected = "IN_PROCESS" if daemon_project is None else "DAEMON"
    if (report.count("Task ':scale:compileKotlin' finished in") != 1 or len(classpaths) != 1
            or versions != [kotlin] or strategy != [expected]):
        raise ValueError(f"Expected a single {expected} compile of :scale with Kotlin {kotlin}, got {versions} {strategy}")
    apps = re.findall(r"^  Kotlin compiler args: .*?-classpath (.+?)(?= -|$)", report, re.MULTILINE)
    if len(apps) != 1:
        raise ValueError("Missing or repeated application compile classpath")
    # Standalone Lite uses kotlin-metadata-jvm. The plugin also supplies Full at compile time.
    for dependency in ("kotlin-stdlib", "kotlin-metadata-jvm" if engine == "lite" else "kotlin-reflect"):
        actual = re.findall(rf"/{dependency}-([0-9][^/:; ]*)\.jar(?:$|[:;])", apps[0])
        if actual != [kotlin]:
            raise ValueError(f"Expected {dependency} {kotlin} on the compile classpath, got {actual}")
    rows = re.findall(r"^    (\S+\.kt)(?: <- (.*))?$", report, re.MULTILINE)
    files = sorted(name for name, _ in rows)
    if daemon_project is not None:
        outputs = daemon_sources(report, daemon_project, engine)
        if (not clean or rows) and files != outputs:
            raise ValueError("Kotlin daemon iterations disagree with the emitted sources")
        files = outputs
    rebuilds = re.findall(r"^  Non-incremental compilation will be performed: (.+)$", report, re.MULTILINE)
    edits = report.count("Incremental compilation completed")
    if report.count("Non-incremental compilation") != len(rebuilds) or report.count("Source changes:") != 1:
        raise ValueError("Inconsistent Kotlin compilation report")
    if clean:
        if len(rebuilds) != 1 or edits or "Source changes: Unknown" not in report or files != sorted(inventory):
            raise ValueError(f"Expected clean compilation of the whole inventory, got {rebuilds} {files}")
        reason = rebuilds[0]
    else:
        changes = re.findall(r"^  Source changes: Known\(modified=\[(.*)], removed=\[], forDependencies=false\)$",
                             report, re.MULTILINE)
        if (rebuilds or edits != 1 or files != [SAMPLE] or not rows[0][1] or len(changes) != 1
                or not changes[0].endswith("/" + SAMPLE) or ", " in changes[0]
                or (daemon_project is not None and changes != [f"{daemon_project}/{SAMPLE}"])):
            raise ValueError(f"Expected an incremental Sample.kt edit only, got {rebuilds} {rows} {changes}")
        reason = rows[0][1]
    return {"files": files, "reason": reason}
