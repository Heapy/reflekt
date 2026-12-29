"""Measure one closed application's release DEX, comparing both outputs on API 36 and checking compatibility on API 26."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
from uuid import uuid4
from zipfile import ZipFile
import zlib

from benchmark_inputs import ORIGINAL as BASELINE, check_input, inputs, verified_sizes, verify_inputs
from closed_r8 import VERSION, r8_jar
from closed_sizes import artifact, dex_files, input_files
from dex_archive import (MIN_API, PAIR_API, SETTINGS, check_context, check_log, encoded, fixture,
                         inventory, machine, read, save)
from gradle_preflight import consumer_help, wrapper
from replay import ROOT, digest


WORK = ROOT / "build/dex-pair"
SIDES = ("before", "after")
LEGACY_INDEX = r"dexsample\.ReflektIndex_[0-9a-f]+"
OPTIONAL = ("kotlin/reflect/full/", "kotlin/reflect/jvm/", "kotlinx/reflect/lite/")
CASES = (("41", "add", 48), ("41", "subtract", 34), ("-5", "add", 2), ("-5", "subtract", -12))


def checked_dex(archive):
    result = dex_files(archive)
    with ZipFile(archive) as source:
        if len(set(source.namelist())) != len(source.namelist()) or source.testzip() is not None:
            raise ValueError(f"Ambiguous or damaged archive {archive}")
        for item in result["files"]:
            data = source.read(item["name"])
            if (struct.unpack_from("<I", data, 8)[0] != zlib.adler32(data[12:])
                    or data[12:32] != hashlib.sha1(data[32:]).digest()):
                raise ValueError(f"Bad DEX checksum in {archive}")
            if any(b"L" + prefix.encode() in data for prefix in OPTIONAL):
                raise ValueError(f"Full or Lite type descriptor in {archive}")
    return result


def verify_release(archive, mapping):
    # Emitting an R8 mapping changes the debug information retained in the DEX.
    header, _, payload = mapping.read_bytes().partition(b"# pg_map_hash: SHA-256 ")
    key, _, content = payload.partition(b"\n")
    identity = hashlib.sha256(content).hexdigest()
    fields = {"compiler": "R8", "compiler_version": VERSION, "min_api": str(MIN_API), "pg_map_id": identity}
    if (not content or key != identity.encode() or b"# pg_map_hash:" in content
            or any(re.findall(rf"^# {name}: (.*)$", header.decode(), re.M) != [value]
                   for name, value in fields.items())):
        raise ValueError(f"Incorrect R8 mapping hash in {mapping}")
    with ZipFile(archive) as source:
        markers = re.findall(rb"~~R8(\{[^\x00]+\})\x00", source.read("classes.dex"))
    expected = {"version": VERSION, "pg-map-id": identity, "compilation-mode": "release",
                "backend": "dex", "r8-mode": "full", "min-api": MIN_API}
    if len(markers) != 1 or not expected.items() <= json.loads(markers[0]).items():
        raise ValueError(f"Unexpected R8 release marker in {archive}")
    return identity


def check_plain_dispatch(mapping):
    """Calculator extends only Any. Inspect both merged and inlined R8 frames."""
    bootstrap = False
    owner = ""
    for line in mapping.read_text().splitlines():
        if line.endswith(":") and not line.startswith((" ", "#")):
            owner = line.partition(" -> ")[0]
        frame = re.match(r"\s+(?:\d+:\d+:)?\S+ ([^\s(]+)\(", line)
        if frame:
            origin, _, method = frame[1].rpartition(".")
            source = origin or owner
            if source.startswith(("io.heapy.reflekt.metadata.linking.", "io.heapy.reflekt.types.graph.")):
                raise ValueError(f"Plain dispatch retained {source}.{method}")
            if source == "ReflektBootstrap" and method == "main":
                bootstrap = True
    if not bootstrap:
        raise ValueError("Missing bootstrap frame in R8 mapping")


def check_index(application, entry):
    with ZipFile(application) as app, ZipFile(entry) as bootstrap:
        services = [name for name in app.namelist()
                    if name.startswith("META-INF/services/") and name.endswith(".ReflektIndex")]
        if len(services) != 1:
            raise ValueError(f"Expected one linked index service in {application}")
        provider = app.read(services[0]).decode().strip().replace(".", "/")
        if (not provider or provider + ".class" not in app.namelist()
                or provider.encode() not in bootstrap.read("ReflektBootstrap.class")
                or b"io/heapy/reflekt/" not in app.read("dexsample/AppKt.class")):
            raise ValueError(f"Missing linked index or lowered calls in {application}")


def check_inputs(paths, published, kotlin, legacy):
    jars = input_files(paths)
    names = verified_sizes(jars, published)
    for path in paths:
        with ZipFile(path) as jar:
            entries = jar.namelist()
            if len(entries) != len(set(entries)) or jar.testzip() is not None:
                raise ValueError(f"Ambiguous or damaged archive {path}")
            classes = [name for name in entries if name.endswith(".class")]
            if any(name.startswith(OPTIONAL) for name in classes):
                raise ValueError(f"Full or Lite in {path}")
            if not classes or any(jar.read(name)[:4] != b"\xca\xfe\xba\xbe" for name in classes):
                raise ValueError(f"Missing or invalid class file in {path}")
    common = {"annotations-13.0.jar", f"kotlin-stdlib-{kotlin}.jar"}
    project = {re.split(r"-(?=\d)", name, maxsplit=1)[0] for name in names
               if name not in common | {"dex-pair.jar", "entry.jar"}}
    required = {"runtime"} if legacy else {"reflekt-core", "reflekt-runtime"}
    if project != required or len(names) != len(required) + 4:
        raise ValueError(f"Unexpected minimal classpath: {names}")
    files = {path.name: path for path in paths}
    check_index(files["dex-pair.jar"], files["entry.jar"])
    return jars, [item for item in jars if item["name"] in common]


def answers(rows, legacy=False):
    if len(rows) != len(CASES):
        raise ValueError("Incomplete sample execution")
    results = []
    for row, (value, operation, expected) in zip(rows, CASES):
        if (set(row) != {"value", "operation", "exit", "output"} or row["value"] != value
                or row["operation"] != operation or type(row["exit"]) is not int):
            raise ValueError(f"Missing sample {operation}({value})")
        if legacy:
            results.append(dict(exit=row["exit"], output=row["output"]))
        elif row["exit"] != 0 or row["output"].splitlines() != [f"DEX result {expected}"]:
            raise ValueError(f"{operation}({value}) failed: {row!r}")
        else:
            results.append(row["output"].strip())
    return results


def run_sample(command, *, rows=None, legacy=False):
    if rows is None:
        rows = []
    for value, operation, _ in CASES:
        run = subprocess.run([*command, value, operation], stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT if legacy else None, text=True)
        rows.append(dict(value=value, operation=operation, exit=run.returncode, output=run.stdout))
    return answers(rows, legacy)


def compare(before, after):
    if before["revision"] != BASELINE or after["revision"] == BASELINE:
        raise ValueError("Unexpected baseline or identical revisions")
    if before["shared"] != after["shared"]:
        raise ValueError("Incompatible DEX comparison inputs")
    expected = [f"DEX result {value}" for _, _, value in CASES]
    if any(side.get(kind) != expected for side in (before, after) for kind in ("jvm", "art")):
        raise ValueError("Incomplete JVM or ART execution")
    result = {}
    for key in ("bytes", "compressedBytes", "classDefs", "methodIds"):
        left, right = before["dex"][key], after["dex"][key]
        result[key] = dict(before=left, after=right, delta=right - left, percent=(right - left) * 100 / left)
    return result


def compile_program(project, kotlin):
    source = fixture(project)
    consumer_help([wrapper(ROOT)], project, [f"compiler={kotlin}"])
    subprocess.run([wrapper(ROOT), "-p", project, f"-Pcompiler={kotlin}", "--no-build-cache", "dexClasspath"],
                   cwd=ROOT, check=True)
    program = project / "build/program"
    subprocess.run(["jar", "--create", "--file", program / "entry.jar", "-C", program, "ReflektBootstrap.class"],
                   check=True)
    return source, sorted(program.glob("*.jar"))


def measure(root, revision, kotlin, output, legacy, pair):
    output.mkdir()
    r8 = r8_jar(ROOT / "build/closed")
    android = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
    with tempfile.TemporaryDirectory(dir=root / "build", prefix="dex-pair-") as directory:
        project = Path(directory)
        source, jars_to_copy = compile_program(project, kotlin)
        # Verify and shrink the archived classpath itself.
        (output / "program").mkdir()
        program = [shutil.copyfile(path, output / "program" / path.name) for path in jars_to_copy]
        jars, libraries = check_inputs(program, revision["published"], kotlin, legacy)
        rules = project / "rules.pro"
        host = machine()
        shared = dict(kotlin=kotlin, host=host, pair=pair, source=source, rules=digest(rules), settings=SETTINGS,
                      r8=artifact(r8), r8Version=VERSION, android=artifact(android), libraries=libraries)
        receipt = dict(host=host, pair=pair, side=output.name, jars=jars, runs=[])
        jvm = run_sample(["java", "-Xverify:all", "-cp", os.pathsep.join(map(str, program)), "ReflektBootstrap"],
                         rows=receipt["runs"])
        save(output / "jvm.json", receipt)
        archive, mapping = output / "app.zip", output / "mapping.txt"
        command = ["java", "-Xmx2g", "-cp", r8, "com.android.tools.r8.R8", *SETTINGS, "--pg-conf", rules,
                   "--lib", android, "--pg-map-output", mapping, "--output", archive, *program]
        log = output / "r8.log"
        with log.open("w") as stream:
            process = subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT)
        print(log.read_text(), flush=True)
        process.check_returncode()
        check_log(log)
        if input_files(program) != jars or artifact(r8) != shared["r8"] or artifact(android) != shared["android"]:
            raise ValueError("Program or toolchain changed between JVM verification and R8")
    verify_release(archive, mapping)
    if not legacy:
        check_plain_dispatch(mapping)
    return dict(**revision, shared=shared, jars=jars, jvm=jvm, dex=checked_dex(archive),
                archive=artifact(archive), mapping=artifact(mapping), log=artifact(log))


def build(baseline, kotlin):
    before, after = inputs(baseline), inputs(ROOT)
    if before["revision"] != BASELINE or before["dirty"] or after["dirty"]:
        raise ValueError(f"Use clean checkouts anchored to {BASELINE}")
    WORK.mkdir()
    run = uuid4().hex
    pair = {"before": measure(baseline, before, kotlin, WORK / "before", True, run),
            "after": measure(ROOT, after, kotlin, WORK / "after", False, run)}
    verify_inputs(before, baseline)
    verify_inputs(after)
    save(WORK / "staged.json", pair)


def verify_legacy_failure(code, output, identity):
    # The unmodified baseline calls Class.getPackageName before dispatch. Android 26 lacks it.
    prefix = ('Exception in thread "main" java.lang.NoSuchMethodError: No virtual method '
              'getPackageName()Ljava/lang/String; in class Ljava/lang/Class; or its super classes')
    lines = output.splitlines()
    frame = rf"\s+at [^\s(]+\(r8-map-id-{re.escape(identity)}:\d+\)"
    origin = " (declaration of 'java.lang.Class' appears in /system/framework/core-oj.jar)"
    indexes = set(re.findall(rf"^\s+at ({LEGACY_INDEX})\.", output, re.M))
    if (type(code) is not int or code != 1 or len(lines) < 3 or lines[0] not in (prefix, prefix + origin)
            or not all(re.fullmatch(frame, line) for line in lines[1:])
            or len(indexes) != 1
            or "at ReflektBootstrap.main(" not in lines[-1]):
        raise ValueError(f"Unexpected API 26 baseline result ({code}): {output!r}")
    return indexes.pop()


def verify_minimum(proof, staged, identity):
    if (proof["api"] != MIN_API or proof["staged"] != staged or len(proof["before"]) != len(CASES)
            or proof["after"] != [f"DEX result {value}" for _, _, value in CASES]):
        raise ValueError("Missing or stale Android API 26 execution")
    indexes = {verify_legacy_failure(result["exit"], result["output"], identity) for result in proof["before"]}
    if len(indexes) != 1:
        raise ValueError("Inconsistent API 26 baseline index")
    return indexes.pop()


def device_sample(adb, archive, remote, identity, *, rows=None, legacy=False):
    subprocess.run([adb, "push", archive, remote], check=True)
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp) / "device.jar"
        subprocess.run([adb, "pull", remote, path], check=True)
        if digest(path) != identity:
            raise ValueError(f"Changed DEX on device for {remote}")
    return run_sample([adb, "shell", "dalvikvm", "-cp", remote, "ReflektBootstrap"], rows=rows, legacy=legacy)


def summary(result):
    api = result["api"]
    stats = result["comparison"]
    before, after = result["before"], result["after"]
    shared = before["shared"]
    lines = [f"### Android API {api} · Kotlin {shared['kotlin']} · R8 {shared['r8Version']}",
             f"`{before['revision'][:8]}` → `{after['revision'][:8]}` · descriptive sizes for the same verified app.",
             "Both DEX files target API 26. The candidate passed there. The baseline reproduced its",
             "missing Class.getPackageName failure on API 26. Both passed on the same API 36 emulator.",
             "", "| Post-R8 DEX | Before | After | Change |", "| --- | ---: | ---: | ---: |"]
    for key, row in stats.items():
        lines.append(f"| {key} | {row['before']} | {row['after']} | {row['delta']:+} ({row['percent']:+.2f}%) |")
    return "\n".join(lines) + "\n"


def checked_stage(root, head, kotlin):
    stage = root / "staged.json"
    pair = read(stage)
    if set(pair) != set(SIDES) or pair["before"]["shared"] != pair["after"]["shared"]:
        raise ValueError("Missing or mixed DEX inputs")
    shared = pair["after"]["shared"]
    check_context(shared, kotlin)
    for name in SIDES:
        folder, data = root / name, pair[name]
        check_input(data, name, head)
        inventory(folder, ("app.zip", "mapping.txt", "jvm.json", "r8.log", "program"))
        program = folder / "program"
        inventory(program, [jar["name"] for jar in data["jars"]])
        jars, libraries = check_inputs(sorted(program.iterdir()), data["published"], kotlin, name == "before")
        receipt = read(folder / "jvm.json")
        if (receipt["side"] != name or receipt["host"] != shared["host"] or receipt["pair"] != shared["pair"]
                or receipt["jars"] != jars or data["jars"] != jars or libraries != shared["libraries"]
                or data["jvm"] != answers(receipt["runs"])):
            raise ValueError(f"Unpaired JVM execution for {name}")
        archive, mapping, log = folder / "app.zip", folder / "mapping.txt", folder / "r8.log"
        actual = dict(archive=artifact(archive), mapping=artifact(mapping), log=artifact(log), dex=checked_dex(archive))
        if any(encoded(data[key]) != encoded(value) for key, value in actual.items()):
            raise ValueError(f"Changed DEX, mapping or log for {name}")
        data.update(actual)
        check_log(log)
        identity = verify_release(archive, mapping)
        if name == "before":
            # Check the generated index name as well as the map ID in each stack frame.
            index, = re.findall(rf"^{LEGACY_INDEX} -> ({LEGACY_INDEX}):$", mapping.read_text(), re.M)
            legacy = identity, index
    return pair, digest(stage), legacy


def device_proof(receipt, api, host, staged, legacy):
    if (type(receipt["api"]) is not int or receipt["api"] != api
            or receipt["staged"] != staged or receipt["host"] != host):
        raise ValueError(f"Unexpected API {api} device, host or archive")
    proof = dict(api=api, staged=staged, before=answers(receipt["before"], api == MIN_API),
                 after=answers(receipt["after"]))
    if api == MIN_API:
        identity, index = legacy
        if verify_minimum(proof, staged, identity) != index:
            raise ValueError("Missing API 26 baseline index in the R8 mapping")
    return proof


def inspect_pair(root, head, kotlin):
    pair, staged, legacy = checked_stage(root, head, kotlin)
    host = pair["after"]["shared"]["host"]
    minimum = device_proof(read(root / "art-minimum.json"), MIN_API, host, staged, legacy)
    art = device_proof(read(root / "art-pair.json"), PAIR_API, host, staged, legacy)
    for name in SIDES:
        pair[name]["art"] = art[name]
    receipts = {name: digest(root / name) for name in
                ("before/jvm.json", "after/jvm.json", "art-minimum.json", "art-pair.json")}
    return dict(schema=3, api=PAIR_API, minimum=minimum, receipts=receipts, **pair, comparison=compare(**pair))


def replay(folder, after, kotlin):
    """Reconstruct sizes and execution from downloaded evidence without running any archived programs."""
    root = Path(folder)
    inventory(root, (*SIDES, "staged.json", "art-minimum.json", "art-pair.json", "report.json", "summary.md"))
    report = inspect_pair(root, after, kotlin)
    if ((root / "report.json").read_bytes() != encoded(report)
            or (root / "summary.md").read_bytes() != summary(report).encode()):
        raise ValueError("Reported DEX comparison differs from raw evidence")
    return report


def android():
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb"
    api = subprocess.check_output([adb, "shell", "getprop", "ro.build.version.sdk"], text=True).strip()
    if api not in (str(MIN_API), str(PAIR_API)):
        raise ValueError(f"Unexpected Android API {api}")
    api = int(api)
    candidate = read(WORK / "staged.json")["after"]
    head = os.environ.get("GITHUB_SHA", candidate["revision"])
    kotlin = os.environ.get("COMPILER", candidate["shared"]["kotlin"])
    pair, staged, legacy = checked_stage(WORK, head, kotlin)
    host = pair["after"]["shared"]["host"]
    observed = dict(api=api, staged=staged, host=machine())
    for name in SIDES:
        remote = f"/data/local/tmp/reflekt-{name}.jar"
        observed[name] = []
        device_sample(adb, WORK / name / "app.zip", remote, pair[name]["archive"]["sha256"],
                      rows=observed[name], legacy=name == "before" and api == MIN_API)
    device_proof(observed, api, host, staged, legacy)
    if api == MIN_API:
        save(WORK / "art-minimum.json", observed)
        return
    save(WORK / "art-pair.json", observed)
    report = inspect_pair(WORK, head, kotlin)
    save(WORK / "report.json", report)
    (WORK / "summary.md").write_text(summary(report))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    stage = commands.add_parser("build")
    stage.add_argument("baseline", type=Path)
    stage.add_argument("kotlin", choices=("2.4.21", "2.5.0"))
    commands.add_parser("android")
    audit = commands.add_parser("replay")
    audit.add_argument("folder", type=Path)
    audit.add_argument("--after", required=True)
    audit.add_argument("--kotlin", required=True, choices=("2.4.21", "2.5.0"))
    args = parser.parse_args()
    if args.action == "build":
        build(args.baseline.resolve(), args.kotlin)
    elif args.action == "android":
        android()
    else:
        print(summary(replay(args.folder, args.after, args.kotlin)), end="")
