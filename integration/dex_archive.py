"""Inputs and raw receipts for the offline release DEX comparison."""
import hashlib
import json
from pathlib import Path
import platform
import re
import shutil
import tempfile

from closed_r8 import SHA256, VERSION
from replay import ROOT, digest, toolchain

FIXTURE = ROOT / "integration/dex-pair"
MIN_API = 26
PAIR_API = 36
SETTINGS = ["--release", "--min-api", str(MIN_API)]


def fixture(project):
    shutil.copytree(FIXTURE, project, dirs_exist_ok=True)
    shutil.copyfile(ROOT / "integration/gradle.properties", project / "gradle.properties")
    settings = (ROOT / "integration/settings.gradle.kts").read_text().split("rootProject.name", 1)[0]
    (project / "settings.gradle.kts").write_text(settings + 'rootProject.name = "dex-pair"\n')
    return digest(project)


def machine():
    # Keep a cross-stage identity without publishing the runner's hostname.
    if not platform.node():
        raise ValueError("Missing host identity")
    return dict(toolchain(), node=hashlib.sha256(platform.node().encode()).hexdigest())


def gradle_distribution():
    lines = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text().splitlines()
    return next(line.split("=", 1)[1] for line in lines if line.startswith("distributionUrl="))


def check_context(shared, kotlin):
    with tempfile.TemporaryDirectory() as work:
        source = fixture(Path(work))
    host = shared["host"]
    if (shared["kotlin"] != kotlin or shared["source"] != source or shared["rules"] != digest(FIXTURE / "rules.pro")
            or shared["settings"] != SETTINGS or shared["r8Version"] != VERSION
            or not re.fullmatch("[a-f0-9]{32}", shared["pair"])
            or set(host) != {"java", "gradle", "machine", "system", "python", "node"}
            or not all(isinstance(s, str) and s.strip() for s in host.values())
            or not re.fullmatch("[a-f0-9]{64}", host["node"]) or host["gradle"] != gradle_distribution()
            or not re.match(r'(openjdk|java) version "17[."]', host["java"])):
        raise ValueError("Expected the pinned DEX fixture, JDK 17, Kotlin and R8 release settings")
    for item, name in ((shared["r8"], f"r8-{VERSION}.jar"), (shared["android"], "android.jar")):
        if (set(item) != {"name", "bytes", "sha256"} or item["name"] != name
                or type(item["bytes"]) is not int or item["bytes"] <= 0 or not re.fullmatch("[a-f0-9]{64}", item["sha256"])):
            raise ValueError(f"Bad toolchain input {name}")
    if shared["r8"]["sha256"] != SHA256:
        raise ValueError("Mismatched R8 checksum")


def check_log(log):
    if re.search(r"malformed kotlin\.metadata|error occurred when parsing kotlin metadata", log.read_text(), re.I):
        raise ValueError(f"Unreadable Kotlin metadata in {log}")


def inventory(folder, names):
    if folder.is_symlink() or not folder.is_dir() or {p.name for p in folder.iterdir()} != set(names):
        raise ValueError(f"Unexpected or missing evidence in {folder}")
    if any(p.is_symlink() for p in folder.iterdir()):
        raise ValueError(f"Linked evidence in {folder}")


def encoded(value):
    return (json.dumps(value, indent=2, allow_nan=False) + "\n").encode()


def save(path, value):
    path.write_bytes(encoded(value))


def read(path):
    raw = path.read_bytes()
    value = json.loads(raw)
    if raw != encoded(value):
        raise ValueError(f"Non-canonical or duplicate JSON fields in {path}")
    return value
