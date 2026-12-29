"""One physical fixture, isolated K2 and verifier JVMs, no transformed runtime fallback."""
from collections import Counter
import json
import os
import re
import resource
import subprocess
from time import monotonic

from compiler_audit import register_providers
from compiler_mutation.evidence import save
from compiler_mutation.plan import file_hash
from compiler_mutation.runner import JVM, MARKER, artifact, execute, normalize, report
from decision_trace import read_trace
from fuzz.observations import event_counts, expected, operations
from optimization_matrix import PASSES, variants


def cpu():
    usage = resource.getrusage(resource.RUSAGE_CHILDREN)
    return usage.ru_utime + usage.ru_stime


class TrialError(RuntimeError):
    pass


def launch(folder, phase, command, timeout=90):
    log = folder / (phase + ".log")
    start, before = monotonic(), cpu()
    status = "timeout"
    try:
        status = execute(command, log, timeout)
    except subprocess.TimeoutExpired as e:
        raise TrialError(f"{phase} timeout in {folder}") from e
    finally:
        usage = resource.getrusage(resource.RUSAGE_CHILDREN)
        save(folder / (phase + ".json"), dict(command=list(map(str, command)), status=status,
             seconds=monotonic() - start, cpu=cpu() - before, maxrss=usage.ru_maxrss,
             log=file_hash(log)))
    if status:
        raise TrialError(f"{phase} failed ({status}): {log}")
    return log.read_text()


def compile_kotlin(folder, cp, sources, plugin, libraries, mode, dest):
    args = [*JVM, "-Xmx1536m", "-cp", cp["compiler"], "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xverify-ir=error", "-d", dest]
    path = [cp["full"], *libraries]
    if plugin:
        path.append(cp["runtime"])
        args.append(f"-Xplugin={plugin}")
        flags = ["mode=REPORT", "rewriteReflection=true", "jvmIndex=true", "traceDecisions=true"]
        disabled = sorted(set(PASSES) - set(variants()[mode]))
        if disabled:
            flags.append("disabledOptimizations=" + "|".join(disabled))
        for flag in flags:
            args.extend(["-P", "plugin:io.heapy.reflekt:" + flag])
    return launch(folder, "compiler", [*args, "-classpath", os.pathsep.join(map(str, path)), *sources])


def extraction_skip(src):
    kotlin = sorted(src.glob("*/Parent.kt"))
    if not kotlin:
        return "All parents are already Java binaries"
    for path in kotlin:
        if not re.search(r"^open class Parent<T> \{$", path.read_text(), re.M):
            return f"{path.parent.name} requires a public open parent"
    return None


def parents(src, folder, cp, binary=False):
    folder.mkdir(parents=True)
    libraries = []
    java = sorted(src.glob("*/Parent.java"))
    if java:
        dest = folder / "java"
        launch(folder, "javac", ["javac", "--release", "17", "-proc:none", "-d", dest, *java])
        libraries.append(dest)
    kotlin = sorted(src.glob("*/Parent.kt"))
    if binary and kotlin:
        # Keep the parent index in the binary. An unindexed Kotlin library needs fallback.
        dest = folder / "classes"
        compile_kotlin(folder, cp, kotlin, binary, [], "enabled", dest)
        providers = register_providers(dest)
        for file in kotlin:
            if not any(p.startswith(f"generated.{file.parent.name}.") for p in providers):
                raise TrialError(f"Missing extracted parent provider for {file}")
        library = folder / "parents.jar"
        launch(folder, "jar", ["jar", "cf", library, "-C", dest, "."])
        libraries.append(library)
    return libraries


def verify_routes(src, log, providers):
    report(log)
    decisions = read_trace(normalize(log))
    for file in src.glob("Full[0-9]*.kt"):
        key = "p" + file.stem[4:]
        if not any(p.startswith(f"generated.{key}.") for p in providers):
            raise ValueError(f"Missing provider for {key}")
        routes = [d for d in decisions if d.file == file.name]
        reached = {d.operation.split("|")[4] for d in routes if d.route in ("Direct", "Indexed", "Constant")}
        if not reached:
            raise ValueError(f"No transformed calls in {file}")
        checks = {op for name, op in operations(file) if name == key}
        if (src / "recipes.csv").exists() or checks & {"invoke", "named", "platform"}:
            required = {"members", "parameters"}
            for observation, method in (("output", "returnType"), ("bounds", "typeParameters"),
                                        ("invoke", "call"), ("named", "callBy"), ("marker", "hasAnnotation")):
                if observation in checks:
                    required.add(method)
            if "platform" in checks:
                required.update({"returnType", "typeParameters"})
            if required - reached or any(d.route in ("Fallback", "Unsupported", "Invalid") for d in routes):
                raise ValueError(f"Wrong inherited signature path in {file}: {reached}")


def transcript(src, version, output, reference=None):
    rows = [line for line in output.splitlines() if not line.startswith("Picked up JAVA_TOOL_OPTIONS:")]
    text = "\n".join(rows) + "\n"
    if reference is None:
        expected(src, version, "full", text)
        direct = {}
        for row in rows:
            _, key, op, *fields = row.split("\t")
            if op == "direct":
                direct[key] = fields
            if op in ("invoke", "named") and direct.get(key) != fields:
                raise ValueError(f"Full {op} disagrees with Kotlin dispatch for {key}")
    else:
        def identity(line):
            fields = line.split("\t")
            if (len(fields) != 7 or fields[0] != "observe" or not fields[3]
                    or (fields[3] == "-") != bool(fields[4])
                    or fields[5] != event_counts(fields[6].split(",") if fields[6] else [])):
                raise ValueError(f"Malformed observation: {line}")
            return fields[1:3]
        if list(map(identity, rows)) != list(map(identity, reference.splitlines())):
            raise ValueError("Missing, reordered, repeated or unknown observation")
    return text


def run(src, folder, version, cp, libraries, plugin=None, mode="enabled", reference=None):
    folder.mkdir(parents=True)
    classes = folder / "classes"
    sources = sorted(src.glob("*.kt"))
    if not any(p.suffix == ".jar" for p in libraries):
        sources.extend(sorted(src.glob("*/Parent.kt")))
    log = compile_kotlin(folder, cp, sources, plugin, libraries, mode, classes)
    providers = register_providers(classes)
    if plugin:
        verify_routes(src, log, providers)
    elif providers:
        raise TrialError("Unexpected providers in Full consumer")
    path = os.pathsep.join(map(str, [classes, cp["runtime" if plugin else "full"], *libraries]))
    output = launch(folder, "application", [*JVM, "-Xverify:all", "-cp", path, "harness.FullKt"], 30)
    text = transcript(src, version, output, reference)
    hits = sorted(map(int, MARKER.findall(log)))
    if len(hits) != len(set(hits)):
        raise TrialError("Duplicate mutation markers")
    row = dict(status="ok", values={line.split("\t")[1] + "." + line.split("\t")[2]: line
                                    for line in text.splitlines()}, hits={"consumer": hits}, caller=None,
               artifact=artifact(classes), providers=providers, trace=normalize(log))
    save(folder / "result.json", row)
    return text, row


def costs(root):
    totals = Counter()
    for path in root.rglob("*.json"):
        if path.stem not in ("compiler", "javac", "application", "jar", "generation"):
            continue
        data = json.loads(path.read_text())
        if "cpu" not in data:
            continue
        phase = path.stem if path.stem in ("generation", "application") else "compilation"
        for key in ("cpu", "seconds"):
            totals[phase + "_" + key] += data[key]
        totals["peak_child_rss"] = max(totals["peak_child_rss"], data.get("maxrss", 0))
    return dict(totals)
