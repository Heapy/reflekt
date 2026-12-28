"""Run one typed observation per JVM and retain its input identity, class output and both streams."""
import os
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile, ZipInfo

from compiler_mutation.evidence import save
from compiler_mutation.plan import PREFIX, VERSIONS, file_hash
from compiler_mutation.runner import JVM, MARKER, artifact
from compiler_profile_control import load, payload
from compiler_profile_evidence import archive_digest, compact, host_failure
from compiler_profile_shards import exact_entries
from . import evidence as ev
from . import specification as spec

HERE = Path(__file__).parent
K2 = ("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17",
      "-Xverify-ir=error", "-module-name", "probe")
EXTRA = {"scope": ("Peer.kt",), "shared": ("Peer.kt",),
         "files": ("Peer.kt", "Multi.kt", "Selected.kt", "Excluded.kt", "Ordinary.kt", "PropertyOnly.kt")}
ENV = {key: value for key, value in os.environ.items()
       if key not in {"JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"}}


def prepare(plan, jar, cp, compiler, work, rows, profiles, options):
    slots = set() if options["map_only"] else {s["slot"] for s in rows.values()}
    generated = payload(plan, jar, compiler, work, slots)
    for version in VERSIONS:
        root = work / version
        prefix = PREFIX + version + "/"
        for name, data in generated.files.items():
            if name.startswith(prefix) and name.endswith(".class"):
                out = root / "base" / name[len(prefix):]
                ev.require(out.resolve().is_relative_to((root / "base").resolve()), "Invalid versioned class name")
                out.parent.mkdir(parents=True, exist_ok=True)
                out.write_bytes(data)
        tools = root / "tools"
        tools.mkdir()
        sources = [HERE / "Probe.java"]
        typed = profiles.intersection(spec.TYPED)
        if profiles - typed:
            sources.append(HERE / "Direct.java")
        if typed:
            sources.append(HERE / "Typed.java")
        classpath = os.pathsep.join((str(root / "base"), cp[version]["compiler"]))
        subprocess.run(["javac", "-proc:none", "--release", "17", "-encoding", "UTF-8", "-cp", classpath,
                        "-d", tools, *sources], check=True, env=ENV)
        if typed:
            with ZipFile(root / "phase.jar", "w") as archive:
                archive.writestr(ZipInfo("META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar"),
                                 b"Typed\n")
                for path in sorted(tools.glob("*.class")):
                    archive.writestr(ZipInfo(path.name), path.read_bytes())
            for profile in typed:
                (root / (profile.title() + ".kt")).write_text(spec.program(profile, options["positive"]))
            if "scope" in typed:
                # Model an unchanged file from the same output directory, compiled before this invocation.
                subprocess.run([*JVM, "-Xmx1536m", "-cp", cp[version]["compiler"], *K2,
                                "-classpath", cp[version]["full"], "-d", root / "previous", HERE / "Previous.kt"],
                               timeout=options["timeout"], check=True, env=ENV)
            for filename in {f for name in typed for f in EXTRA.get(name, ())}:
                shutil.copyfile(HERE / filename, root / filename)
    # Include the variants and marker classes compiled from this inventory.
    return artifact(work)


def command(work, version, cp, row, role, folder, positive=False):
    name = row["profile"]
    root = work / version
    base = root / "base"
    target = row["owner"] + ".class"
    active = base
    if role == "coverage":
        active = work / "coverage" / version
    elif role in ev.MUTANTS:
        arm = "marked" if role == "marked" else "plain"
        active = root / arm / row["id"]
        variant = work / arm / version / f"{row['slot']}.class"
        ev.require(file_hash(base / target) != file_hash(variant), "Identical mutation payload")
        (active / target).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(variant, active / target)
    entries = [str(root / "tools"), str(base), cp["compiler"]]
    if active != base:
        entries.insert(0, str(active))
    if role in ("coverage", "marked"):
        entries.insert(0, str(work / "tools"))
    plain = role == "backend"
    owner = [] if plain else ["-Dphase.owner=" + row["owner"]]
    stamp = None if plain else file_hash(active / target)
    args = [*JVM, "-Xmx1536m", *owner, "-cp", cp["compiler"] if plain else os.pathsep.join(entries)]
    if name not in spec.TYPED:
        return [*args, "Direct", name], stamp
    sources = [root / (name.title() + ".kt")]
    sources.extend(root / f for f in EXTRA.get(name, ()))
    inputs = [cp["full"]]
    if name == "scope":
        inputs.append(str(folder / "classes"))
    plugin = [] if plain else ["-Xplugin=" + str(root / "phase.jar")]
    probe = {"scope": "companions", "parts": "withProperties"}.get(name, name) if positive else name
    return [*args, "-Dphase.contract=" + probe, *K2,
            "-classpath", os.pathsep.join(inputs), *plugin, "-d", folder / "classes", *sources], stamp


def execute(folder, args, stamp, timeout, previous=None):
    folder.mkdir(parents=True)
    if previous is not None:
        shutil.copytree(previous, folder / "classes")
    with (folder / "stdout.log").open("wb") as out, (folder / "stderr.log").open("wb") as err:
        try:
            status = subprocess.run(args, stdout=out, stderr=err, timeout=timeout, env=ENV).returncode
        except subprocess.TimeoutExpired:
            status = "timeout"
    compact(folder)
    save(folder / "receipt.json", dict(status=status, owner=stamp,
                                        files={p.name: file_hash(p) for p in folder.iterdir()}))


def read(folder, stamp, row, role, count, backend=None, expected=None):
    receipt = load(folder / "receipt.json")
    status = receipt["status"]
    names = {"stdout.log", "stderr.log"}
    typed = row["profile"] in spec.TYPED
    archive = folder / "classes.zip"
    if typed and (status == 0 or archive.exists()):
        names.add("classes.zip")
    exact_entries(folder, names | {"receipt.json"})
    ev.same(receipt, dict(status=status, owner=stamp, files={f: file_hash(folder / f) for f in names}), "Receipt")
    stdout, stderr = ((folder / (stream + ".log")).read_text() for stream in ("stdout", "stderr"))
    if role == "backend":
        ev.require(type(status) is int and status == 0 and not stdout and not stderr, "Clean K2 compilation failed")
        return archive_digest(archive)
    if status != 0:
        problem = ev.read(stdout, stderr, status, {}, stamp, count)
        if status != "timeout" and role in ev.MUTANTS:
            hits = list(map(int, MARKER.findall(stderr)))
            if hits != ([row["slot"]] if role == "marked" else []):
                return {"status": "harness_error", "reason": "Missing or unexpected markers in failed run"}
        return host_failure(folder, problem)
    if typed and archive_digest(archive) != backend:
        return {"status": "unexpected_backend_change"}
    try:
        return ev.read(stdout, stderr, status, expected or spec.ANSWERS[row["profile"]], stamp, count)
    except ValueError as ex:
        return {"status": "harness_error", "reason": str(ex)[:180]}


def check_backend(work, version, cp, archive):
    classpath = os.pathsep.join((str(work / version / "tools"), cp["compiler"]))
    result = subprocess.run([*JVM, "-cp", classpath, "Probe", archive], capture_output=True,
                            check=True, timeout=30, text=True, env=ENV)
    ev.require(not result.stderr, f"Unexpected descriptor verifier output: {result.stderr[:180]}")
    spec.check_descriptors(result.stdout.splitlines())
