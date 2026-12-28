"""Run one K2 compiler and one verifier JVM per trial."""
from collections import Counter
import os
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

from decision_trace import CoverageMismatch, read_trace
from mode_diagnostics import diagnostics
from .plan import PREFIX, ROOT, TOOLS, digest, file_hash

SOURCES = [ROOT / "integration/operations" / name for name in ("Model.kt", "Observe.kt")] + [ROOT / "portable/catalog/src/commonMain/kotlin/Catalog.kt", TOOLS / "Program.kt"]
MARKER = re.compile(r"^Reflekt mutation site (\d+)$", re.M)
JVM = ["java", "-XX:ActiveProcessorCount=2", "-XX:TieredStopAtLevel=1"]


class Payload:
    def __init__(self, path, work):
        self.path = path
        self.work = work
        with ZipFile(path) as jar:
            self.files = {name: jar.read(name) for name in jar.namelist()}
            if len(self.files) != len(jar.infolist()):
                raise ValueError(f"Duplicate entries in {path}")
        self.helper = "io/heapy/reflekt/campaign/Hit.class"

    def write(self, version, dest, slot=None, owner=None, arm="marked"):
        target = PREFIX + version + "/"
        if target + self.helper in self.files:
            raise ValueError("The control JAR already contains the marker")
        if slot is None:
            base = self.work / "coverage" / version
            patches = {target + p.relative_to(base).as_posix(): p.read_bytes() for p in base.rglob("*.class")}
        else:
            body = (self.work / arm / version / f"{slot}.class").read_bytes()
            patches = {target + owner + ".class": body}
        if not patches or any(name not in self.files or self.files[name] == data for name, data in patches.items()):
            raise ValueError("Empty, unresolved or identical class edit")
        with ZipFile(dest, "w") as archive:
            for name, contents in self.files.items():
                archive.writestr(name, patches.get(name, contents))
            if arm == "marked":
                archive.writestr(target + self.helper, (self.work / "tools" / self.helper).read_bytes())


def normalize(log):
    """Translate only the CLI location envelope to the Gradle format used by the shared trace reader."""
    lines = []
    for line in log.splitlines():
        if line.startswith("info: reflekt compilation report: "):
            lines.append(line.replace("info: reflekt ", "i: Reflekt ", 1))
        elif "info: reflekt decision " in line or "info: reflekt REPORT: " in line:
            lines.append(re.sub(r"^(.+\.kt:\d+:\d+): info: reflekt ", r"i: \1 Reflekt ", line))
    return "\n".join(lines)


def java_sites(messages):
    return sorted([op, reason] for p, _, _, op, reason in messages
                  if Path(p).name == "Program.kt" and op in ("getDeclaredMethod", "getName"))


def report(log, *, capture_coverage=False):
    text = normalize(log)
    coverage = "consistent"
    try:
        rows = read_trace(text)
    except CoverageMismatch as failure:
        if not capture_coverage:
            raise
        rows = failure.rows
        coverage = dict(expected=failure.expected, actual=failure.actual)
    users = Counter((d.source, d.line, d.column, d.operation.split("|")[4]) for d in rows if d.risk)
    messages = diagnostics(text, "REPORT")
    if Counter(message[:4] for message in messages) != users:
        raise ValueError("Public REPORT sites disagree with the decision trace")
    return {"trace": digest(text), "diagnostics": java_sites(messages), "calls": len(rows), "coverage": coverage}


class SampleError(ValueError):
    """The application exited successfully but did not emit the agreed observation protocol."""


def samples(log, program, scenario=None):
    names = re.findall(r'\bprobe\("([^"]+)"\)', program)
    if not names or len(names) != len(set(names)):
        raise ValueError("Incomplete or duplicate named scenarios")
    if scenario is not None:
        if scenario not in names:
            raise ValueError(f"Unknown scenario {scenario}")
        names = [scenario]
    expected = {name + "/" + mode for name in names for mode in ("true", "false")}
    values = {}
    for line in log.splitlines():
        if line.startswith("Picked up JAVA_TOOL_OPTIONS:"):
            continue
        match = re.fullmatch(r"sample\|([^|]+)\|(true|false)\|(\d+\|\d+\|.*)", line)
        if not match:
            raise SampleError(f"Unexpected application output: {line[:200]}")
        key = match[1] + "/" + match[2]
        if key in values or key not in expected:
            raise SampleError(f"Unknown or repeated observation {key}")
        values[key] = match[3]
    if values.keys() != expected:
        raise SampleError(f"Missing named observations: {sorted(expected - values.keys())}")
    return values


def execute(command, log, timeout):
    with log.open("w") as stream:
        return subprocess.run(command, cwd=ROOT, timeout=timeout, stdout=stream, stderr=subprocess.STDOUT).returncode


def prepare_inputs(paths, work):
    # Compile a real binary dependency without Reflekt. Exercise metadata spilling with a 1,025-element annotation.
    wide = work / "IndexedBag.kt"
    entries = ", ".join(map(str, range(1025)))
    wide.write_text(f"package specimen\n\n@Codes([{entries}]) class IndexedBag\n")
    prepared = {}
    for version, cp in paths.items():
        library = work / f"library-{version}.jar"
        subprocess.run([*JVM, "-Xmx1024m", "-cp", cp["compiler"], "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp["full"],
                        "-d", library, TOOLS / "Library.kt"], check=True, cwd=ROOT, timeout=90)
        prepared[version] = dict(cp, extra=wide, library=str(library))
    return prepared


def compile_program(inputs, folder, plugin, timeout):
    classes = folder / "classes"
    args = [*JVM, "-Xmx1536m", "-cp", inputs["compiler"], "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xverify-ir=error", "-d", classes]
    path = os.pathsep.join([inputs["full"], inputs["dsl"], inputs["library"]])
    if plugin:
        args.extend([f"-Xplugin={plugin}"])
        for option in ("mode=REPORT", "rewriteReflection=true", "jvmIndex=true", "portable=true", "traceDecisions=true"):
            args.extend(["-P", "plugin:io.heapy.reflekt:" + option])
        path += os.pathsep + inputs["runtime"]
    return execute([*args, "-classpath", path, *SOURCES, inputs["extra"]], folder / "compiler.log", timeout)


def run_program(inputs, folder, plugin, timeout, *, scenario=None, logfile=None, split_stderr=False):
    classes = folder / "classes"
    if plugin:
        services = classes / "META-INF/services"
        services.mkdir(parents=True, exist_ok=True)
        indexes = sorted(str(p.relative_to(classes).with_suffix("")).replace(os.sep, ".")
                         for p in classes.rglob("ReflektIndex_*.class") if "$" not in p.name)
        (services / "io.heapy.reflekt.index.ReflektIndex").write_text("".join(name + "\n" for name in indexes))
    classpath = os.pathsep.join([str(classes), inputs["runtime" if plugin else "full"], inputs["dsl"], inputs["library"]])
    selector = [scenario] if scenario is not None else []
    target = logfile or folder / "application.log"
    command = [*JVM, "-Xmx512m", "-Xverify:all", "-cp", classpath, "specimen.ProgramKt",
               "plugin" if plugin else "oracle", *selector]
    if not split_stderr:
        return execute(command, target, timeout)
    # Pin the JUL record layout, excluding local dates and making the logger and source auditable.
    command[1:1] = ["-Duser.language=en", "-Djava.util.logging.SimpleFormatter.format=%3$s|%2$s|%4$s|%5$s%6$s%n"]
    with target.open("w") as out, target.with_suffix(".stderr.log").open("w") as err:
        return subprocess.run(command, cwd=ROOT, timeout=timeout, stdout=out, stderr=err).returncode


def artifact(classes):
    return digest({p.relative_to(classes).as_posix(): file_hash(p)
                   for p in sorted(classes.rglob("*")) if p.is_file()})
