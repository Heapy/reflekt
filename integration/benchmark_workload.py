"""Identify the code and third-party dependencies shared by two audit revisions."""
import hashlib
from io import BytesIO
import re
import subprocess
import tarfile

from benchmark_inputs import CLASSPATH_PROTOCOL, ROOT, verified_sizes

SOURCES = {"typed-invoke": ("main", "full"),
           "handles": ("main", "full", "lite"), "api": ("main", "full", "lite"), "dispatch": ("main", "full", "lite", "dispatch"),
           "misses": ("main", "full", "lite"),
           "cache": ("main", "full", "lite", "dispatch", "receivers"),
           "generic": ("main", "full", "lite", "calls", "callsFull", "callsLite"),
           "scale": ("main", "full"), "adapters": ("main", "full", "lite")}
PROBES = {"main/java/perf/AllocationProbe.java", "dispatch/java/perf/DispatchAllocationProbe.java"}


def compiler(settings):
    match = re.search(rb'kotlin\("jvm"\)\s+version providers\.gradleProperty\("compiler"\)\.getOrElse\("([0-9.]+)"\)',
                      settings)
    if not match:
        raise ValueError("Missing Kotlin compiler version in workload settings")
    return match[1].decode()


def source_root(suite):
    return "scale/src" if suite in ("scale", "adapters") else "api-benchmarks/src"


def identity(settings, files, suite, origin):
    digest = hashlib.sha256()
    selected = 0
    for name in sorted(files):
        if name.split("/")[0] not in SOURCES[suite] or (name in PROBES and suite != "typed-invoke"):
            continue
        content = files[name]
        if name == "main/kotlin/perf/Workload.kt":
            # ApiCalls.main checks the adapter package before JMH. The package moved with the Lite module.
            content = content.replace(b'it.javaClass.name.startsWith("io.heapy.reflekt.lite.") == liteBridge',
                                      b'it.javaClass.name.startsWith("io.heapy.reflekt.") == liteBridge', 1)
        digest.update(name.encode() + b"\0" + hashlib.sha256(content).digest())
        selected += 1
    if not selected:
        raise ValueError(f"No {suite} workload sources")
    return dict(kotlin=compiler(settings), sha256=digest.hexdigest(), origin=origin)


def workload(project, suite):
    root = project / source_root(suite)
    files = {path.relative_to(root).as_posix(): path.read_bytes() for path in root.rglob("*") if path.is_file()}
    return identity((project / "settings.gradle.kts").read_bytes(), files, suite, "fixture")


def archived_workload(revision, suite):
    """Older artifacts have no digest. Only checked-in sources can be recovered for them."""
    if not re.fullmatch(r"[a-f0-9]{40}", revision):
        raise ValueError("Expected a complete commit ID for archived workload verification")
    settings = "integration/settings.gradle.kts"
    prefix = f"integration/{source_root(suite)}/"
    try:
        tree = subprocess.check_output(["git", "archive", revision, settings, prefix], cwd=ROOT)
    except subprocess.CalledProcessError as error:
        raise ValueError(f"Fetch {revision} to verify this historical workload") from error
    with tarfile.open(fileobj=BytesIO(tree)) as archive:
        files = {member.name[len(prefix):]: archive.extractfile(member).read()
                 for member in archive if member.isfile() and member.name.startswith(prefix)}
        return identity(archive.extractfile(settings).read(), files, suite, "checkout")


def dependencies(work, artifact, report):
    scale = "size" in artifact
    jars = artifact["size"]["dependencies"] if scale else artifact["jars"]
    external = {name: size for name, size in jars.items()
                if not name.startswith(("runtime-", "reflekt-")) and name != "api-benchmarks.jar"}
    stdlib = [name for name in external if name.startswith("kotlin-stdlib-")]
    if stdlib != [f"kotlin-stdlib-{work['kotlin']}.jar"]:
        raise ValueError(f"Kotlin runtime {stdlib} does not match the workload compiler {work['kotlin']}")
    # Historical artifacts only contain name/size maps. Never compare them with verified lists.
    field = "runtimeJars" if scale else "classpath"
    if "classpathProtocol" not in report and field not in artifact:
        return external
    protocol = report.get("classpathProtocol")
    if type(protocol) is not int or protocol != CLASSPATH_PROTOCOL or not artifact.get(field):
        raise ValueError("Missing or unknown runtime classpath protocol")
    entries = artifact[field]
    if not scale and entries[0]["name"] != "api-benchmarks.jar":
        raise ValueError("Missing application at the start of the runtime classpath")
    if verified_sizes(entries, report["published"]) != jars:
        raise ValueError("Runtime classpath disagrees with reported JAR sizes")
    return [entry for entry in entries if entry["name"] in external]


def require_same(inputs):
    before, after = inputs["before"], inputs["after"]
    if before != after:
        raise ValueError(f"Different workload inputs: {before} vs {after}")
    return before
