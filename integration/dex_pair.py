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
from zipfile import ZipFile
import zlib

from benchmark_inputs import inputs, verified_sizes, verify_inputs
from closed_r8 import VERSION, r8_jar
from closed_sizes import artifact, dex_files, input_files
from gradle_preflight import consumer_help, wrapper
from replay import ROOT, digest, toolchain


BASELINE = "b3aed5fc5fbef38a8e649a47406a275f5816a08d"
WORK = ROOT / "build/dex-pair"
FIXTURE = ROOT / "integration/dex-pair"
MIN_API = 26
PAIR_API = 36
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


def run_sample(command):
    lines = []
    for value, operation, result in CASES:
        output = subprocess.check_output([*command, value, operation], text=True)
        if output.splitlines() != [f"DEX result {result}"]:
            raise ValueError(f"{operation}({value}) failed: {output!r}")
        lines.append(output.strip())
    return lines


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
    shutil.copytree(FIXTURE, project, dirs_exist_ok=True)
    shutil.copyfile(ROOT / "integration/gradle.properties", project / "gradle.properties")
    settings = (ROOT / "integration/settings.gradle.kts").read_text().split("rootProject.name", 1)[0]
    (project / "settings.gradle.kts").write_text(settings + 'rootProject.name = "dex-pair"\n')
    source = digest(project)
    consumer_help([wrapper(ROOT)], project, [f"compiler={kotlin}"])
    subprocess.run([wrapper(ROOT), "-p", project, f"-Pcompiler={kotlin}", "--no-build-cache", "dexClasspath"],
                   cwd=ROOT, check=True)
    program = project / "build/program"
    subprocess.run(["jar", "--create", "--file", program / "entry.jar", "-C", program, "ReflektBootstrap.class"],
                   check=True)
    return source, sorted(program.glob("*.jar"))


def measure(root, revision, kotlin, output, legacy):
    output.mkdir()
    r8 = r8_jar(ROOT / "build/closed")
    android = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
    settings = ["--release", "--min-api", str(MIN_API)]
    with tempfile.TemporaryDirectory(dir=root / "build", prefix="dex-pair-") as directory:
        project = Path(directory)
        source, program = compile_program(project, kotlin)
        jars, libraries = check_inputs(program, revision["published"], kotlin, legacy)
        rules = project / "rules.pro"
        shared = dict(kotlin=kotlin, host=toolchain(), source=source, rules=digest(rules), settings=settings,
                      r8=artifact(r8), r8Version=VERSION, android=artifact(android), libraries=libraries)
        jvm = run_sample(["java", "-Xverify:all", "-cp", os.pathsep.join(map(str, program)), "ReflektBootstrap"])
        archive, mapping = output / "app.zip", output / "mapping.txt"
        command = ["java", "-Xmx2g", "-cp", r8, "com.android.tools.r8.R8", *settings, "--pg-conf", rules,
                   "--lib", android, "--pg-map-output", mapping, "--output", archive, *program]
        log = output / "r8.log"
        with log.open("w") as stream:
            process = subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT)
        print(log.read_text(), flush=True)
        process.check_returncode()
        if re.search(r"malformed kotlin\.metadata|error occurred when parsing kotlin metadata", log.read_text(), re.I):
            raise ValueError(f"Unreadable Kotlin metadata in {log}")
        if input_files(program) != jars:
            raise ValueError("The program changed between JVM verification and R8")
    verify_release(archive, mapping)
    return dict(**revision, shared=shared, jars=jars, jvm=jvm, dex=checked_dex(archive),
                archive=artifact(archive), mapping=artifact(mapping))


def build(baseline, kotlin):
    before, after = inputs(baseline), inputs(ROOT)
    if before["revision"] != BASELINE or before["dirty"] or after["dirty"]:
        raise ValueError(f"Use clean checkouts anchored to {BASELINE}")
    WORK.mkdir()
    pair = {"before": measure(baseline, before, kotlin, WORK / "before", True),
            "after": measure(ROOT, after, kotlin, WORK / "after", False)}
    verify_inputs(before, baseline)
    verify_inputs(after)
    (WORK / "staged.json").write_text(json.dumps(pair, indent=2) + "\n")


def verify_legacy_failure(code, output, identity):
    # The unmodified baseline calls Class.getPackageName before dispatch. Android 26 lacks it.
    prefix = ('Exception in thread "main" java.lang.NoSuchMethodError: No virtual method '
              'getPackageName()Ljava/lang/String; in class Ljava/lang/Class; or its super classes')
    lines = output.splitlines()
    frame = rf"\s+at [^\s(]+\(r8-map-id-{re.escape(identity)}:\d+\)"
    origin = " (declaration of 'java.lang.Class' appears in /system/framework/core-oj.jar)"
    if (type(code) is not int or code != 1 or len(lines) < 3 or lines[0] not in (prefix, prefix + origin)
            or not all(re.fullmatch(frame, line) for line in lines[1:])
            or not any(re.match(r"\s+at dexsample\.ReflektIndex_[0-9a-f]+\.", line) for line in lines[1:])
            or "at ReflektBootstrap.main(" not in lines[-1]):
        raise ValueError(f"Unexpected API 26 baseline result ({code}): {output!r}")


def verify_minimum(proof, staged, identity):
    if (proof["api"] != MIN_API or proof["staged"] != staged or len(proof["before"]) != len(CASES)
            or proof["after"] != [f"DEX result {value}" for _, _, value in CASES]):
        raise ValueError("Missing or stale Android API 26 execution")
    for result in proof["before"]:
        verify_legacy_failure(result["exit"], result["output"], identity)


def minimum_control(command):
    results = []
    for value, operation, _ in CASES:
        run = subprocess.run([*command, value, operation], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        results.append(dict(exit=run.returncode, output=run.stdout))
    return results


def device_sample(adb, archive, remote, identity, check=run_sample):
    subprocess.run([adb, "push", archive, remote], check=True)
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp) / "device.jar"
        subprocess.run([adb, "pull", remote, path], check=True)
        if digest(path) != identity:
            raise ValueError(f"Changed DEX on device for {remote}")
    return check([adb, "shell", "dalvikvm", "-cp", remote, "ReflektBootstrap"])


def android():
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb"
    api = subprocess.check_output([adb, "shell", "getprop", "ro.build.version.sdk"], text=True).strip()
    if api not in (str(MIN_API), str(PAIR_API)):
        raise ValueError(f"Unexpected Android API {api}")
    staged = WORK / "staged.json"
    pair = json.loads(staged.read_text())
    if pair["before"]["revision"] != BASELINE or pair["after"]["revision"] == BASELINE:
        raise ValueError("Unexpected baseline or identical revisions")
    minimum = WORK / "art-minimum.json"
    observed = dict(api=int(api), staged=digest(staged))
    for name in ("before", "after"):
        side = pair[name]
        archive = WORK / name / "app.zip"
        if side["archive"] != artifact(archive) or side["dex"] != checked_dex(archive):
            raise ValueError(f"Changed DEX archive for {name}")
        mapping = WORK / name / "mapping.txt"
        if side["mapping"] != artifact(mapping):
            raise ValueError(f"Changed mapping for {name}")
        identity = verify_release(archive, mapping)
        if name == "before":
            legacy_id = identity
        remote = f"/data/local/tmp/reflekt-{name}.jar"
        check = minimum_control if name == "before" and int(api) == MIN_API else run_sample
        observed[name] = device_sample(adb, archive, remote, side["archive"]["sha256"], check)
    if int(api) == MIN_API:
        verify_minimum(observed, digest(staged), legacy_id)
        minimum.write_text(json.dumps(observed, indent=2) + "\n")
        return
    proof = json.loads(minimum.read_text())
    verify_minimum(proof, digest(staged), legacy_id)
    for name in ("before", "after"):
        pair[name]["art"] = observed[name]
    stats = compare(**pair)
    result = dict(schema=2, api=int(api), minimum=proof, **pair, comparison=stats)
    (WORK / "report.json").write_text(json.dumps(result, indent=2) + "\n")
    before, after = pair["before"], pair["after"]
    shared = before["shared"]
    lines = [f"### Android API {api} · Kotlin {shared['kotlin']} · R8 {shared['r8Version']}",
             f"`{before['revision'][:8]}` → `{after['revision'][:8]}` · descriptive sizes for the same verified app.",
             "Both DEX files target API 26. The candidate passed there. The baseline reproduced its",
             "missing Class.getPackageName failure on API 26. Both passed on the same API 36 emulator.",
             "", "| Post-R8 DEX | Before | After | Change |", "| --- | ---: | ---: | ---: |"]
    for key, row in stats.items():
        lines.append(f"| {key} | {row['before']} | {row['after']} | {row['delta']:+} ({row['percent']:+.2f}%) |")
    text = "\n".join(lines) + "\n"
    print(text)
    (WORK / "summary.md").write_text(text)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    stage = commands.add_parser("build")
    stage.add_argument("baseline", type=Path)
    stage.add_argument("kotlin", choices=("2.4.21", "2.5.0"))
    commands.add_parser("android")
    args = parser.parse_args()
    if args.action == "build":
        build(args.baseline.resolve(), args.kotlin)
    else:
        android()
