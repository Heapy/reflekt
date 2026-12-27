"""Verify the Kotlin compiler and source set used by a scale build."""
import re

SAMPLE = "scale/src/main/kotlin/Sample.kt"


def source_inventory(project, engine):
    adapter = "lite" if engine in ("lite", "reflektLite") else "full"
    return [file.relative_to(project).as_posix() for group in ("main", adapter)
            for file in (project / "scale/src" / group).rglob("*.kt")]


def compilation(report, kotlin, inventory, clean, *, engine="full"):
    """Check the compiler that actually ran and the complete file set, including duplicate iterations."""
    report = report.replace("\\", "/")
    classpaths = re.findall(r"^  \[KOTLIN] Kotlin compiler classpath: (.+)$", report, re.MULTILINE)
    versions = re.findall(r"/kotlin-compiler-embeddable-([^\s/:;]+)\.jar(?:$|[:;])", "\n".join(classpaths))
    strategy = re.findall(r"^  Finished executing kotlin compiler using (\S+) strategy$", report, re.MULTILINE)
    if (report.count("Task ':scale:compileKotlin' finished in") != 1 or len(classpaths) != 1
            or versions != [kotlin] or strategy != ["IN_PROCESS"]):
        raise ValueError(f"Expected a single in-process compile of :scale with Kotlin {kotlin}, got {versions} {strategy}")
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
                or not changes[0].endswith("/" + SAMPLE) or ", " in changes[0]):
            raise ValueError(f"Expected an incremental Sample.kt edit only, got {rebuilds} {rows} {changes}")
        reason = rows[0][1]
    return {"files": files, "reason": reason}
